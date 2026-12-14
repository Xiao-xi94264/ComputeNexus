package com.computenexus.dto;

import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.RecommendationResultStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 一条推荐结果：本次筛选采用的方案、费用结果与当前入口状态。
 *
 * <p>{@code estimatedTotalCost} 与 {@code currency} 是筛选时保存的金额，不随报价更新变化；
 * {@code entryStatus} 与 {@code rentalEntryUrl} 是读取时的入口状态，入口后来失效时
 * 不再给出可跳转地址（沿用公开查询的可见性口径）。
 * {@code sortBasis} 是筛选时保存的排序依据（词汇表「排序依据」）：逐项偏好的匹配结果
 * 与稳定顺序，解释本行的排列位置，不参与任何筛选或排序判定。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RecommendationResultView(long resultId,
                                       long offerId,
                                       String gpuModelName,
                                       int gpuCount,
                                       String configuration,
                                       BigDecimal estimatedTotalCost,
                                       String currency,
                                       RecommendationResultStatus status,
                                       OfferEntryStatus entryStatus,
                                       String rentalEntryUrl,
                                       Instant recordedAt,
                                       JsonNode sortBasis,
                                       JsonNode unmetConditions) {
}
