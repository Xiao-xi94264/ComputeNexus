package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.GpuModel;
import com.computenexus.domain.OfferConfiguration;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.Platform;
import com.computenexus.dto.CsvImportRowResult;
import com.computenexus.dto.OfferConfigurationRequest;
import com.computenexus.dto.ReferenceQuoteRequest;
import com.computenexus.mapper.GpuModelRepository;
import com.computenexus.mapper.OfferConfigurationRepository;
import com.computenexus.mapper.PlatformRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

/**
 * CSV 导入的单行处理器：一行 = 一份方案配置 + 一份参考报价，整体在一个事务内提交或回滚。
 *
 * <p>处理顺序与单条维护一致：先按 {@link OfferConfigurationService#validate} 校验方案字段，
 * 再按方案组合唯一约束（第三方平台、来源链接、GPU 型号、卡数、配套配置，规格第 3 节）查找既有方案；
 * 命中则复用该方案登记报价，未命中则新建方案（入口状态固定为尚未确认可用）后登记报价。
 * 报价登记完全复用 {@link ReferenceQuoteRegistrationService}：来源校验、核验时间解析、
 * 「方案 + 核验时间」去重与按核验时间计算到期时间的口径都由此保证。
 *
 * <p>任何失败都以 {@link BizException} 向调用方抛出，不在本方法内捕获：
 * 异常穿过 {@code @Transactional} 边界时该行整体回滚，失败行不会留下方案或报价的部分写入；
 * 每行一个独立事务，失败也不影响其他已处理行。调用方 {@link CsvOfferImportService} 在
 * 事务之外捕获异常并生成拒绝回执。
 *
 * <p>批内重复按行序逐条应用规格第 3 节规则：先登记的行写入，后到的相同行视为原样重复；
 * 同核验时间但内容不同的后到行按 {@code QUOTE_CONFLICT} 拒绝。
 */
@Component
public class CsvOfferImportRowProcessor {

    private final OfferConfigurationService offerConfigurationService;

    private final OfferConfigurationRepository offerConfigurationRepository;

    private final PlatformRepository platformRepository;

    private final GpuModelRepository gpuModelRepository;

    private final ReferenceQuoteRegistrationService referenceQuoteRegistrationService;

    public CsvOfferImportRowProcessor(OfferConfigurationService offerConfigurationService,
                                      OfferConfigurationRepository offerConfigurationRepository,
                                      PlatformRepository platformRepository,
                                      GpuModelRepository gpuModelRepository,
                                      ReferenceQuoteRegistrationService referenceQuoteRegistrationService) {
        this.offerConfigurationService = offerConfigurationService;
        this.offerConfigurationRepository = offerConfigurationRepository;
        this.platformRepository = platformRepository;
        this.gpuModelRepository = gpuModelRepository;
        this.referenceQuoteRegistrationService = referenceQuoteRegistrationService;
    }

    /**
     * 处理一行 CSV 数据：方案与报价按同一事务提交。
     *
     * @param rowNumber 数据行序号（从 1 开始，不含表头）
     * @param row       表头列名到字段值的映射
     * @return 登记回执：已登记或原样重复，均带方案与报价编号
     * @throws BizException 该行任一环节不成立时抛出，方案与报价整体不写入
     */
    @Transactional
    public CsvImportRowResult importRow(int rowNumber, Map<String, String> row) {
        OfferConfiguration offer = offerConfigurationService.validate(offerRequest(row));

        Optional<OfferConfiguration> existing = offerConfigurationRepository.findByCombination(
                offer.getPlatformId(), offer.getSourceUrl(), offer.getGpuModelId(),
                offer.getGpuCount(), offer.getConfiguration());
        long offerId;
        if (existing.isPresent()) {
            offerId = existing.get().getId();
        } else {
            offerId = insertNewOffer(offer);
        }

        // 报价登记复用单条入口：来源、核验时间、计费明细校验，方案 + 核验时间去重，
        // 到期时间按核验时间加平台当时有效期一次算定。
        QuoteRegistrationResult result = referenceQuoteRegistrationService
                .register(Long.toString(offerId), quoteRequest(row));
        return CsvImportRowResult.registered(rowNumber, !result.created(), offerId, result.quote().getId());
    }

    private long insertNewOffer(OfferConfiguration offer) {
        // 新建路径先核对引用存在性：组合唯一约束不覆盖外键，依赖数据库外键会把
        // PLATFORM_NOT_FOUND / GPU_MODEL_NOT_FOUND 变成约束异常，丢失业务错误码。
        requirePlatform(offer.getPlatformId());
        requireGpuModel(offer.getGpuModelId());
        offer.setEntryStatus(OfferEntryStatus.UNCONFIRMED);
        try {
            return offerConfigurationRepository.insert(offer);
        } catch (DuplicateKeyException e) {
            // 并发写入同一组合：与单条维护同口径返回重复记录。
            throw new BizException(ErrorCode.DUPLICATE_RECORD,
                    "同一平台下的来源链接、GPU 型号、卡数与配套配置已登记");
        }
    }

    private Platform requirePlatform(long platformId) {
        return platformRepository.findById(platformId)
                .orElseThrow(() -> new BizException(ErrorCode.PLATFORM_NOT_FOUND, "第三方平台不存在"));
    }

    private GpuModel requireGpuModel(long gpuModelId) {
        return gpuModelRepository.findById(gpuModelId)
                .orElseThrow(() -> new BizException(ErrorCode.GPU_MODEL_NOT_FOUND, "GPU 型号不存在"));
    }

    private OfferConfigurationRequest offerRequest(Map<String, String> row) {
        OfferConfigurationRequest request = new OfferConfigurationRequest();
        request.setPlatformId(requirePositiveLong(row.get("platformId"), "第三方平台编号"));
        request.setGpuModelId(requirePositiveLong(row.get("gpuModelId"), "GPU 型号编号"));
        request.setGpuCount(requirePositiveInt(row.get("gpuCount"), "卡数"));
        request.setConfiguration(row.get("configuration"));
        request.setSourceUrl(row.get("offerSourceUrl"));
        request.setRentalEntryUrl(optionalText(row.get("rentalEntryUrl")));
        return request;
    }

    private ReferenceQuoteRequest quoteRequest(Map<String, String> row) {
        ReferenceQuoteRequest request = new ReferenceQuoteRequest();
        request.setSourceUrl(row.get("quoteSourceUrl"));
        request.setVerifiedAt(optionalText(row.get("verifiedAt")));
        request.setCurrency(optionalText(row.get("currency")));
        request.setBillingMode(optionalText(row.get("billingMode")));
        request.setUnitPrice(requireAmount(row.get("unitPrice"), "计费单价"));
        request.setFixedFee(optionalAmount(row.get("fixedFee"), "固定费用"));
        request.setBillingQuantity(optionalAmount(row.get("billingQuantity"), "计费用量"));
        request.setMandatoryFee(optionalAmount(row.get("mandatoryFee"), "必收项"));
        return request;
    }

    /**
     * 编号列：空白视为缺失交给校验给「不能为空」；非数字是行内数据问题，按入参不合法拒绝。
     */
    private Long requirePositiveLong(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.INVALID_INPUT, field + "必须是正整数");
        }
    }

    private Integer requirePositiveInt(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.INVALID_INPUT, field + "必须是正整数");
        }
    }

    /**
     * 金额列：空白视为缺失（计费明细未知项保持缺失，规格第 3 节）；非数字按报价不成立拒绝。
     */
    private BigDecimal requireAmount(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(raw);
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.INVALID_QUOTE, field + "必须是数字");
        }
    }

    private BigDecimal optionalAmount(String raw, String field) {
        return raw == null || raw.isBlank() ? null : requireAmount(raw, field);
    }

    private String optionalText(String raw) {
        return raw == null || raw.isBlank() ? null : raw;
    }
}
