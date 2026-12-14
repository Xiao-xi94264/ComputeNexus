package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.CollectionRun;
import com.computenexus.domain.CollectionRunStatus;
import com.computenexus.domain.OfferConfiguration;
import com.computenexus.domain.Platform;
import com.computenexus.domain.ReferenceQuote;
import com.computenexus.dto.ReferenceQuoteRequest;
import com.computenexus.mapper.CollectionRunRepository;
import com.computenexus.mapper.OfferConfigurationRepository;
import com.computenexus.mapper.PlatformRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 自动采集的内部接口：调用第三方平台接入适配器，把成功采集结果接入统一报价登记并保存采集记录。
 *
 * <p>第三方平台接入保持抽象：本类只依赖 {@link ThirdPlatformCollector}，不绑定任何具体平台，
 * 平台选择与外网请求都在适配器实现里（本票不选平台、不加外网定时任务）。
 *
 * <p>处理顺序固定：方案存在性 → 调用适配器取得采集结果 → 复用 2-7 的统一报价登记
 * （来源链接、真实核验时间、币种与计费明细的校验、去重，以及 2-9 的平台有效期在登记时
 * 一次算定到期时间）→ 成功后保存采集记录。报价与采集记录在同一个事务内提交。
 *
 * <p>适配器读取官方来源失败（抛出异常）即一次采集失败（12 票）：保存状态 {@code FAILED}
 * 与失败原因的采集记录后原样重抛，报价、核验时间与到期时间均不改动；失败记录在独立的
 * 新事务中提交，不随后续异常回滚，可经 2-2 的管理员采集记录查询回查。
 *
 * <p>登记失败（来源不合规、报价不成立、核验时间冲突等）沿 2-7 的错误码抛出
 * {@link BizException}，不写入报价，也不留下采集记录；采集结果关联方案与目标不一致按
 * 接入实现有误整批拒绝，同样不留记录。
 */
@Service
public class QuoteCollectionService {

    private static final String OFFER_ID_MESSAGE = "方案编号必须是正整数";

    private static final String OFFER_NOT_FOUND_MESSAGE = "算力租赁方案不存在";

    /** 与 07 票登记服务一致的防御性不变量：V6 外键保证平台存在，不作为本接口的契约错误。 */
    private static final String PLATFORM_NOT_FOUND_MESSAGE = "第三方平台不存在";

    /** 采集记录原因字段的最大长度，与 V13 的 {@code reason} 列宽一致。 */
    private static final int REASON_MAX_LENGTH = 500;

    private final OfferConfigurationRepository offerConfigurationRepository;

    private final PlatformRepository platformRepository;

    private final ReferenceQuoteRegistrationService referenceQuoteRegistrationService;

    private final CollectionRunRepository collectionRunRepository;

    private final ClockProvider clockProvider;

    /** 失败采集记录专用事务模板：以 REQUIRES_NEW 提交，保证记录在异常重抛后仍然落库。 */
    private final TransactionTemplate failureRecordTemplate;

    public QuoteCollectionService(OfferConfigurationRepository offerConfigurationRepository,
                                  PlatformRepository platformRepository,
                                  ReferenceQuoteRegistrationService referenceQuoteRegistrationService,
                                  CollectionRunRepository collectionRunRepository,
                                  ClockProvider clockProvider,
                                  PlatformTransactionManager transactionManager) {
        this.offerConfigurationRepository = offerConfigurationRepository;
        this.platformRepository = platformRepository;
        this.referenceQuoteRegistrationService = referenceQuoteRegistrationService;
        this.collectionRunRepository = collectionRunRepository;
        this.clockProvider = clockProvider;
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.failureRecordTemplate = template;
    }

    /**
     * 对指定方案执行一次自动采集：适配器读取官方来源，成功结果经统一报价登记落库，
     * 并保存一条可追溯到该报价及其来源的成功采集记录；适配器失败则保存失败记录并原样重抛。
     *
     * @param collector 第三方平台接入适配器，由调用方按待采集的平台提供
     * @param offerId   采集目标的算力租赁方案编号
     * @return 登记得到的参考报价与保存的采集记录编号
     * @throws BizException 编号非法返回 {@link ErrorCode#INVALID_INPUT}；方案不存在返回
     *                      {@link ErrorCode#OFFER_NOT_FOUND}；采集结果未通过登记校验时按
     *                      2-7 的口径返回对应错误码。适配器抛出的异常在保存失败采集记录后
     *                      原样重抛，已登记报价不受影响
     */
    @Transactional
    public QuoteCollectionOutcome collect(ThirdPlatformCollector collector, long offerId) {
        if (offerId < 1) {
            throw new BizException(ErrorCode.INVALID_INPUT, OFFER_ID_MESSAGE);
        }
        OfferConfiguration offer = offerConfigurationRepository.findById(offerId)
                .orElseThrow(() -> new BizException(ErrorCode.OFFER_NOT_FOUND, OFFER_NOT_FOUND_MESSAGE));
        Platform platform = platformRepository.findById(offer.getPlatformId())
                .orElseThrow(() -> new BizException(ErrorCode.PLATFORM_NOT_FOUND, PLATFORM_NOT_FOUND_MESSAGE));

        if (!platform.isMainlandChinaVerified()) {
            throw new BizException(ErrorCode.INVALID_INPUT, "平台尚未通过中国大陆服务与人民币计价核验");
        }

        QuoteCollectionResult result;
        try {
            result = collector.collect(
                    new QuoteCollectionTarget(offerId, platform.getId(), platform.getName(), offer.getGpuCount(), offer.getSourceUrl()));
        } catch (RuntimeException e) {
            recordFailedRun(platform, offerId, e);
            throw e;
        }
        // 采集结果必须仍然指向本次目标方案：适配器返回别的方案说明接入实现有误，整批拒绝。
        if (result.offerId() != offerId) {
            throw new BizException(ErrorCode.INVALID_INPUT,
                    "采集结果关联的方案编号与目标方案不一致");
        }

        // 复用 2-7 的统一报价登记：校验、去重与到期计算（含 2-9 的平台有效期）都在该路径内。
        ReferenceQuote quote = referenceQuoteRegistrationService
                .register(Long.toString(offerId), toRequest(result))
                .quote();

        // 成功后保存采集记录：状态 SUCCESS，原因留空，记录指向平台与本次登记报价所属的方案。
        CollectionRun run = new CollectionRun();
        run.setPlatformId(platform.getId());
        run.setRecordedAt(clockProvider.now());
        run.setStatus(CollectionRunStatus.SUCCESS);
        run.setOfferId(offerId);
        long runId = collectionRunRepository.insert(run);

        return new QuoteCollectionOutcome(runId, quote);
    }

    /**
     * 保存一次采集失败的记录：状态 FAILED，原因取适配器异常的说明，指向平台与目标方案。
     *
     * <p>记录时间取当前时钟。记录在 REQUIRES_NEW 事务中提交：本方法返回后调用方原样重抛
     * 异常，外层采集事务会回滚，失败记录必须留存供管理员回查。记录落库自身的异常不掩盖
     * 采集失败原因，挂为 suppressed 后仍由调用方原样重抛。
     */
    private void recordFailedRun(Platform platform, long offerId, RuntimeException failure) {
        CollectionRun run = new CollectionRun();
        run.setPlatformId(platform.getId());
        run.setRecordedAt(clockProvider.now());
        run.setStatus(CollectionRunStatus.FAILED);
        run.setReason(reasonOf(failure));
        run.setOfferId(offerId);
        try {
            failureRecordTemplate.executeWithoutResult(status -> collectionRunRepository.insert(run));
        } catch (RuntimeException e) {
            failure.addSuppressed(e);
        }
    }

    /**
     * 失败原因取异常说明；说明缺失时退回异常类型名，超长截断到采集记录原因列宽。
     */
    private String reasonOf(RuntimeException failure) {
        String message = failure.getMessage();
        String reason = message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
        return reason.length() > REASON_MAX_LENGTH ? reason.substring(0, REASON_MAX_LENGTH) : reason;
    }

    /**
     * 采集结果转统一报价登记入参：字段一一对应，未知计费项保持缺失。
     */
    private ReferenceQuoteRequest toRequest(QuoteCollectionResult result) {
        ReferenceQuoteRequest request = new ReferenceQuoteRequest();
        request.setSourceUrl(result.sourceUrl());
        request.setVerifiedAt(result.verifiedAt() == null ? null : result.verifiedAt().toString());
        request.setCurrency(result.currency());
        request.setBillingMode(result.billingMode());
        request.setUnitPrice(result.unitPrice());
        request.setFixedFee(result.fixedFee());
        request.setBillingQuantity(result.billingQuantity());
        request.setMandatoryFee(result.mandatoryFee());
        return request;
    }
}
