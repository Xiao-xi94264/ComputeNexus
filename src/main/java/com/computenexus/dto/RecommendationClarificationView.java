package com.computenexus.dto;

import com.computenexus.domain.ClarificationKind;
import com.computenexus.domain.ClarificationStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;

/**
 * 本人可回查的一条追问记录：追问内容、当前状态与本人的回答。
 *
 * <p>尚未回答时省略回答内容与回答时间；已回答时回答内容按保存时的 JSON 结构返回
 * （租用时长是数值，预算是金额与币种的 JSON 对象）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RecommendationClarificationView(long questionId,
                                               ClarificationKind questionKind,
                                               String question,
                                               ClarificationStatus status,
                                               JsonNode answer,
                                               Instant recordedAt,
                                               Instant answeredAt) {
}
