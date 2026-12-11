package com.computenexus.dto;

import com.computenexus.domain.RecommendationRequestStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 本人选型需求详情：已保存的条件、状态与需求内容。
 *
 * <p>必须满足的条件与排序偏好按写入时的 JSON 结构原样返回；未填写时省略，
 * 调用方据「缺失」判断仍需补充的信息。追问记录与推荐结果由 04 与 02 票追加，
 * 本票只返回选型需求自身的字段。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RecommendationRequestDetail(long requestId,
                                          String content,
                                          RecommendationRequestStatus status,
                                          JsonNode mustSatisfyConditions,
                                          JsonNode sortPreferences,
                                          BigDecimal rentalDurationHours,
                                          BigDecimal budgetAmount,
                                          String currency,
                                          Instant recordedAt) {
}
