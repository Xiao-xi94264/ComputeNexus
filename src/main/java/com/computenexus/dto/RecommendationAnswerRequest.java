package com.computenexus.dto;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 追问回答请求体：追问记录编号与回答内容。
 *
 * <p>回答内容的形状由追问类型决定：租用时长是小时数值（如 {@code 10}），
 * 预算是金额与币种的对象（如 {@code {"amount":250.00,"currency":"CNY"}}）。
 * 形状不符按 422 {@code INVALID_ANSWER} 拒绝，不做猜测或宽松解析。
 */
public class RecommendationAnswerRequest {

    /** 追问记录编号，必填且为正整数。 */
    private Long questionId;

    /** 回答内容，形状随追问类型而定。 */
    private JsonNode answer;

    public Long getQuestionId() {
        return questionId;
    }

    public void setQuestionId(Long questionId) {
        this.questionId = questionId;
    }

    public JsonNode getAnswer() {
        return answer;
    }

    public void setAnswer(JsonNode answer) {
        this.answer = answer;
    }
}
