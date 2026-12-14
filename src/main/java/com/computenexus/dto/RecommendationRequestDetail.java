package com.computenexus.dto;

import com.computenexus.domain.RecommendationRequestStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 本人选型需求详情：已保存的条件、状态、需求内容、追问记录与本次筛选结果。
 *
 * <p>必须满足的条件与排序偏好按写入时的 JSON 结构原样返回；未填写时省略，
 * 调用方据「缺失」判断仍需补充的信息。追问记录按提问顺序返回，已回答的带回答内容；
 * 推荐结果按保存顺序返回，无结果时为空数组。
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
                                          Instant recordedAt,
                                          List<RecommendationClarificationView> clarifications,
                                          List<RecommendationResultView> recommendationResults,
                                          List<RecommendationResultView> alternatives,
                                          JsonNode noMatchReasons,
                                          List<RecommendationConstraintChangeView> constraintChangeHistory) {
}
