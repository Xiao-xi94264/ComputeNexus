package com.computenexus.dto;

import com.computenexus.domain.ReferenceQuote;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 已登记参考报价的返回结构：保存下来的来源链接、币种、计费明细、核验时间与到期时间。
 *
 * <p>未知的计费项不返回，也不补 0，与规格第 3 节「未知项保持缺失」一致。
 * 报价状态不在本响应内，读取时按到期时间判定，属于报价查询与到期边界的功能范围。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReferenceQuoteResponse(long quoteId,
                                     long offerId,
                                     String sourceUrl,
                                     String currency,
                                     String billingMode,
                                     BigDecimal unitPrice,
                                     BigDecimal fixedFee,
                                     BigDecimal billingQuantity,
                                     BigDecimal mandatoryFee,
                                     Instant verifiedAt,
                                     Instant expiresAt) {

    public static ReferenceQuoteResponse of(ReferenceQuote quote) {
        return new ReferenceQuoteResponse(quote.getId(), quote.getOfferId(), quote.getSourceUrl(),
                quote.getCurrency(), quote.getBillingMode(), quote.getUnitPrice(), quote.getFixedFee(),
                quote.getBillingQuantity(), quote.getMandatoryFee(), quote.getVerifiedAt(),
                quote.getExpiresAt());
    }
}
