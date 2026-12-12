package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Platform;
import com.computenexus.dto.QuoteWindowUpdateRequest;
import com.computenexus.dto.QuoteWindowUpdateResponse;
import com.computenexus.mapper.PlatformRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 第三方平台报价有效期配置。只更新既有平台的有效期，不新建平台，也不改写任何报价记录。
 *
 * <p>校验顺序固定：编号格式 → 请求体 → 平台存在性 → 写入。入参问题先于数据库访问报出。
 * 报价有效期沿用登记时的正整数小时口径（规格第 5 节）；更新接口的报价有效期是必填入参
 * （规格第 4 节未标注「可选」），缺失时不回落默认 24 小时，按 {@code INVALID_INPUT} 拒绝。
 *
 * <p>生效范围按规格第 2.2 节：新有效期只用于随后登记的报价。报价登记时按当时的有效期
 * 一次算定到期时间（见 {@link ReferenceQuoteRegistrationService}），因此本服务只更新
 * {@code platform.quote_validity_hours}，不回改任何 {@code reference_quote} 行。
 */
@Service
public class PlatformQuoteWindowService {

    private static final String PLATFORM_ID_MESSAGE = "平台编号必须是正整数";

    private static final String PLATFORM_NOT_FOUND_MESSAGE = "第三方平台不存在";

    private final PlatformRepository platformRepository;

    public PlatformQuoteWindowService(PlatformRepository platformRepository) {
        this.platformRepository = platformRepository;
    }

    /**
     * 更新指定平台的报价有效期。
     *
     * @param rawPlatformId 路径上的第三方平台编号
     * @param request       新的报价有效期（必填，正整数小时）
     * @return 平台编号、更新后的有效期与生效范围
     * @throws BizException 编号非法或有效期缺失、非正整数返回 {@link ErrorCode#INVALID_INPUT}；
     *                      平台不存在返回 {@link ErrorCode#PLATFORM_NOT_FOUND}
     */
    @Transactional
    public QuoteWindowUpdateResponse update(String rawPlatformId, QuoteWindowUpdateRequest request) {
        long platformId = parsePlatformId(rawPlatformId);
        int quoteValidityHours = requireQuoteValidityHours(request);

        Platform platform = platformRepository.findById(platformId)
                .orElseThrow(() -> new BizException(ErrorCode.PLATFORM_NOT_FOUND, PLATFORM_NOT_FOUND_MESSAGE));

        // 只改平台口径：已登记报价的到期时间已在各自登记时算定，这里不触碰。
        platform.setQuoteValidityHours(quoteValidityHours);
        Platform saved = platformRepository.save(platform);
        return new QuoteWindowUpdateResponse(saved.getId(), saved.getQuoteValidityHours(),
                QuoteWindowUpdateResponse.APPLIES_TO_SUBSEQUENT_QUOTES);
    }

    /**
     * 报价有效期：必填，且必须是正整数小时。
     */
    private int requireQuoteValidityHours(QuoteWindowUpdateRequest request) {
        if (request == null) {
            throw invalidInput("请求体不能为空");
        }
        Integer quoteValidityHours = request.quoteValidityHours();
        if (quoteValidityHours == null) {
            throw invalidInput("报价有效期不能为空");
        }
        if (quoteValidityHours < 1) {
            throw invalidInput("报价有效期必须是大于 0 的整数小时");
        }
        return quoteValidityHours;
    }

    private long parsePlatformId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(PLATFORM_ID_MESSAGE);
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(PLATFORM_ID_MESSAGE);
        }
        if (value < 1) {
            throw invalidInput(PLATFORM_ID_MESSAGE);
        }
        return value;
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }
}
