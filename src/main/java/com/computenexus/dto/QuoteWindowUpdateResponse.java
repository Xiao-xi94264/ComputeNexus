package com.computenexus.dto;

/**
 * 第三方平台报价有效期更新结果：新有效期与生效范围。
 *
 * <p>{@code quoteValidityHours} 是落库后的生效值，本次更新立即成为该平台后续登记报价的口径。
 * {@code appliesTo} 恒为 {@link #APPLIES_TO_SUBSEQUENT_QUOTES}，按规格第 2.2 节明确生效范围：
 * 有效期调整只用于随后登记的报价，已登记报价的核验时间与到期时间保持原值。
 */
public record QuoteWindowUpdateResponse(long platformId,
                                        int quoteValidityHours,
                                        String appliesTo) {

    /** 生效范围：随后登记的报价（规格第 2.2 节）。 */
    public static final String APPLIES_TO_SUBSEQUENT_QUOTES = "SUBSEQUENT_QUOTES";
}
