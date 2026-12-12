package com.computenexus.dto;

import com.computenexus.domain.QuoteStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 方案详情和报价历史中的公开报价。
 *
 * <p>状态为 {@link QuoteStatus#PENDING_VERIFICATION} 时只返回状态，
 * 不返回价格、核验时间与来源链接，避免展示未经核验的价格。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OfferQuoteView(QuoteStatus status,
                             Instant verifiedAt,
                             Instant expiresAt,
                             String sourceUrl,
                             String currency,
                             String billingMode,
                             BigDecimal unitPrice,
                             BigDecimal fixedFee,
                             BigDecimal billingQuantity,
                             BigDecimal mandatoryFee) {
}
