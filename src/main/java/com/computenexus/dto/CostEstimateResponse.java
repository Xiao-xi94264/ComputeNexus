package com.computenexus.dto;

import com.computenexus.domain.QuoteStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 费用估算结果：预计总费用，或已知费用与待确认项。
 *
 * <p>报价有效且时长、用量、计费明细齐全时返回 {@code estimatedTotalCost}；
 * 否则返回 {@code knownCost}（现有价格与用量信息能够计算的费用部分）和
 * {@code pendingItems}（缺失的必要信息），不出完整预计总费用。
 * 币种、核验时间与报价状态随报价数据返回；待核验报价没有成功核验结果，
 * 不返回币种与核验时间。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CostEstimateResponse(Long offerId,
                                   QuoteStatus quoteStatus,
                                   String currency,
                                   Instant verifiedAt,
                                   BigDecimal estimatedTotalCost,
                                   BigDecimal knownCost,
                                   List<String> pendingItems) {
}
