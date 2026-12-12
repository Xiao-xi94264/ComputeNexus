package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.SourceLinkValidator;
import com.computenexus.domain.OfferConfiguration;
import com.computenexus.domain.Platform;
import com.computenexus.domain.ReferenceQuote;
import com.computenexus.dto.ReferenceQuoteRequest;
import com.computenexus.mapper.OfferConfigurationRepository;
import com.computenexus.mapper.PlatformRepository;
import com.computenexus.mapper.ReferenceQuoteRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * 通过核验的参考报价登记与去重。
 *
 * <p>校验顺序固定：编号格式 → 请求体（来源、核验时间、币种、计费明细）→ 方案存在性 → 报价时效判定 → 写入。
 * 入参问题先于数据库访问报出；被拒绝的登记不会触碰任何既有记录。
 *
 * <p>到期时间在登记时按「核验时间 + 该方案所属平台当时的报价有效期」算成绝对时刻后落库
 * （规格第 2.2、5 节）：平台未单独配置时取默认 24 小时，后续调整有效期只影响随后登记的报价，
 * 已登记报价的到期时间保持原值。
 *
 * <p>去重口径按规格第 3 节：同一方案同一核验时间只有一份报价。
 * <ul>
 *   <li>核验时间晚于当前最新报价：写入新报价，成为新的最新报价；
 *   <li>核验时间等于当前最新报价且内容相同：视为原样重复登记，返回已有报价；
 *   <li>核验时间等于当前最新报价但内容不同，或早于当前最新报价：拒绝写入，当前报价保持原值。
 * </ul>
 * 唯一约束 {@code uk_reference_quote_offer_verified_at} 作为并发兜底：撞约束时回读既有记录，
 * 按同一口径判定为重复或冲突，不会留下第二条同时间报价。
 *
 * <p>计费明细的固定费用、计费用量与必收项允许缺失（规格第 3 节「未知项保持缺失」），
 * 缺失即保持为空，不补 0；计费方式与计费单价是判断这份报价能否成立的最低要求，必须提供。
 */
@Service
public class ReferenceQuoteRegistrationService {

    /** 与 V6 迁移 {@code reference_quote.currency VARCHAR(8)} 一致。 */
    private static final int CURRENCY_MAX_LENGTH = 8;

    /** 与 V6 迁移 {@code reference_quote.billing_mode VARCHAR(64)} 一致。 */
    private static final int BILLING_MODE_MAX_LENGTH = 64;

    /** 与 V6 迁移中费用列的 {@code DECIMAL(12, 2)} 一致。 */
    private static final int FEE_SCALE = 2;

    /** 与 V6 迁移中 {@code billing_quantity DECIMAL(12, 4)} 一致。 */
    private static final int QUANTITY_SCALE = 4;

    /** {@code DECIMAL(12, 2)} 可容纳的整数位。 */
    private static final int FEE_INTEGER_DIGITS = 10;

    /** {@code DECIMAL(12, 4)} 可容纳的整数位。 */
    private static final int QUANTITY_INTEGER_DIGITS = 8;

    private static final String OFFER_ID_MESSAGE = "方案编号必须是正整数";

    private static final String OFFER_NOT_FOUND_MESSAGE = "算力租赁方案不存在";

    private static final String PLATFORM_NOT_FOUND_MESSAGE = "第三方平台不存在";

    private static final String EARLIER_QUOTE_MESSAGE = "该方案已有更晚核验的报价，不能用较早核验的报价覆盖";

    private static final String CONFLICTING_CONTENT_MESSAGE = "该核验时间已登记内容不同的报价";

    private static final String CONCURRENT_CONFLICT_MESSAGE = "该核验时间的报价正在被并发登记，请重新核对后再提交";

    private final OfferConfigurationRepository offerConfigurationRepository;

    private final PlatformRepository platformRepository;

    private final ReferenceQuoteRepository referenceQuoteRepository;

    public ReferenceQuoteRegistrationService(OfferConfigurationRepository offerConfigurationRepository,
                                             PlatformRepository platformRepository,
                                             ReferenceQuoteRepository referenceQuoteRepository) {
        this.offerConfigurationRepository = offerConfigurationRepository;
        this.platformRepository = platformRepository;
        this.referenceQuoteRepository = referenceQuoteRepository;
    }

    /**
     * 登记一条通过核验的参考报价。
     *
     * @param rawOfferId 路径上的算力租赁方案编号
     * @param request    来源链接、真实核验时间、币种与计费明细
     * @return 登记结果：新建时 {@code created = true}，原样重复登记时返回已有报价且 {@code created = false}
     * @throws BizException 编号非法返回 {@link ErrorCode#INVALID_INPUT}；来源链接不合规返回
     *                      {@link ErrorCode#INVALID_SOURCE}；核验时间、币种或计费明细不成立返回
     *                      {@link ErrorCode#INVALID_QUOTE}；方案不存在返回 {@link ErrorCode#OFFER_NOT_FOUND}；
     *                      核验时间与内容冲突或早于最新报价返回 {@link ErrorCode#QUOTE_CONFLICT}
     */
    @Transactional
    public QuoteRegistrationResult register(String rawOfferId, ReferenceQuoteRequest request) {
        long offerId = parseOfferId(rawOfferId);
        ReferenceQuote quote = validated(request);

        OfferConfiguration offer = offerConfigurationRepository.findById(offerId)
                .orElseThrow(() -> new BizException(ErrorCode.OFFER_NOT_FOUND, OFFER_NOT_FOUND_MESSAGE));
        // 平台由 V6 的外键保证存在，这里是防御性不变量，不是本接口的契约错误（规格第 4 节未列此码）。
        Platform platform = platformRepository.findById(offer.getPlatformId())
                .orElseThrow(() -> new BizException(ErrorCode.PLATFORM_NOT_FOUND, PLATFORM_NOT_FOUND_MESSAGE));

        quote.setOfferId(offerId);
        // 到期时间在登记时一次算定：此后平台调整有效期不再改写这条报价。
        quote.setExpiresAt(quote.getVerifiedAt().plus(platform.getQuoteValidityHours(), ChronoUnit.HOURS));

        Optional<ReferenceQuote> latest = referenceQuoteRepository.findLatestByOfferId(offerId);
        if (latest.isPresent()) {
            ReferenceQuote current = latest.get();
            if (quote.getVerifiedAt().isBefore(current.getVerifiedAt())) {
                throw conflict(EARLIER_QUOTE_MESSAGE);
            }
            if (quote.getVerifiedAt().equals(current.getVerifiedAt())) {
                return existingOrConflict(quote, current);
            }
        }

        long quoteId;
        try {
            quoteId = referenceQuoteRepository.insert(quote);
        } catch (DuplicateKeyException e) {
            // 并发登记同一方案同一核验时间：唯一约束兜底，回读后按同一口径判定重复或冲突。
            ReferenceQuote existing = referenceQuoteRepository
                    .findByOfferIdAndVerifiedAt(offerId, quote.getVerifiedAt())
                    .orElseThrow(() -> conflict(CONCURRENT_CONFLICT_MESSAGE));
            return existingOrConflict(quote, existing);
        }
        quote.setId(quoteId);
        return new QuoteRegistrationResult(quote, true);
    }

    /**
     * 同一核验时间的两种结果：内容相同视为原样重复登记，不同则拒绝且不改动既有记录。
     */
    private QuoteRegistrationResult existingOrConflict(ReferenceQuote candidate, ReferenceQuote existing) {
        if (!candidate.hasSameContentAs(existing)) {
            throw conflict(CONFLICTING_CONTENT_MESSAGE);
        }
        return new QuoteRegistrationResult(existing, false);
    }

    private ReferenceQuote validated(ReferenceQuoteRequest request) {
        if (request == null) {
            throw invalidInput("请求体不能为空");
        }
        ReferenceQuote quote = new ReferenceQuote();
        quote.setSourceUrl(SourceLinkValidator.requirePublicPageUrl(request.getSourceUrl()));
        quote.setVerifiedAt(requireVerifiedAt(request.getVerifiedAt()));
        quote.setCurrency(requireText(request.getCurrency(), "币种", CURRENCY_MAX_LENGTH));
        quote.setBillingMode(requireText(request.getBillingMode(), "计费方式", BILLING_MODE_MAX_LENGTH));
        quote.setUnitPrice(requireAmount(request.getUnitPrice(), "计费单价", FEE_SCALE, FEE_INTEGER_DIGITS));
        quote.setFixedFee(optionalAmount(request.getFixedFee(), "固定费用", FEE_SCALE, FEE_INTEGER_DIGITS));
        quote.setBillingQuantity(optionalAmount(request.getBillingQuantity(), "计费用量",
                QUANTITY_SCALE, QUANTITY_INTEGER_DIGITS));
        quote.setMandatoryFee(optionalAmount(request.getMandatoryFee(), "必收项", FEE_SCALE, FEE_INTEGER_DIGITS));
        return quote;
    }

    /**
     * 真实核验时间必须是可解析的 ISO-8601 绝对时刻，缺失或格式错误都视为报价不成立。
     *
     * <p>截断到微秒：库列按微秒精度保存，先截断再写入与比较，避免回读值与提交值不一致。
     */
    private Instant requireVerifiedAt(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalidQuote("核验时间不能为空");
        }
        try {
            return Instant.parse(raw.trim()).truncatedTo(ChronoUnit.MICROS);
        } catch (DateTimeParseException e) {
            throw invalidQuote("核验时间必须是 ISO-8601 时刻，例如 2026-12-12T04:00:00Z");
        }
    }

    private String requireText(String raw, String field, int maxLength) {
        if (raw == null || raw.isBlank()) {
            throw invalidQuote(field + "不能为空");
        }
        String value = raw.trim();
        if (value.length() > maxLength) {
            throw invalidQuote(field + "长度不能超过 " + maxLength + " 个字符");
        }
        return value;
    }

    private BigDecimal requireAmount(BigDecimal raw, String label, int scale, int maxIntegerDigits) {
        if (raw == null) {
            throw invalidQuote(label + "不能为空");
        }
        if (raw.signum() < 0) {
            throw invalidQuote(label + "不能为负数");
        }
        if (raw.precision() - raw.scale() > maxIntegerDigits) {
            throw invalidQuote(label + "整数位不能超过 " + maxIntegerDigits + " 位");
        }
        try {
            // 不四舍五入：超出列宽的小数位视为不可表示金额，避免静默改写管理员提交的值。
            return raw.setScale(scale, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw invalidQuote(label + "最多保留 " + scale + " 位小数");
        }
    }

    /**
     * 可缺失的计费项：缺失时保持为空，不与 0 等价；提供时按同一口径校验。
     */
    private BigDecimal optionalAmount(BigDecimal raw, String label, int scale, int maxIntegerDigits) {
        return raw == null ? null : requireAmount(raw, label, scale, maxIntegerDigits);
    }

    private long parseOfferId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(OFFER_ID_MESSAGE);
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(OFFER_ID_MESSAGE);
        }
        if (value < 1) {
            throw invalidInput(OFFER_ID_MESSAGE);
        }
        return value;
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }

    private BizException invalidQuote(String message) {
        return new BizException(ErrorCode.INVALID_QUOTE, message);
    }

    private BizException conflict(String message) {
        return new BizException(ErrorCode.QUOTE_CONFLICT, message);
    }
}
