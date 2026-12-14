package com.computenexus.domain;

import org.springframework.data.annotation.Id;

import java.time.Instant;

/**
 * 追问记录（Spring Data JDBC 实体）：保存一次追问及其回答。
 *
 * <p>一条追问只属于一条选型需求，且一条需求的一类关键信息只保存一条追问（库内唯一约束）。
 * 回答内容按 JSON 文本保存，读取时还原结构；状态与回答内容、回答时间由库内约束保持一致。
 */
public class RecommendationClarification {

    @Id
    private Long id;

    /** 所属选型需求。 */
    private Long recommendationRequestId;

    /** 追问类型：决定回答内容的校验口径。 */
    private ClarificationKind questionKind;

    /** 追问内容。 */
    private String questionContent;

    /** 回答内容，JSON 文本；未回答时为 null。 */
    private String answerContent;

    /** 状态：待回答或已回答。 */
    private ClarificationStatus status;

    /** 追问的记录时间。 */
    private Instant recordedAt;

    /** 回答的记录时间；未回答时为 null。 */
    private Instant answeredAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getRecommendationRequestId() {
        return recommendationRequestId;
    }

    public void setRecommendationRequestId(Long recommendationRequestId) {
        this.recommendationRequestId = recommendationRequestId;
    }

    public ClarificationKind getQuestionKind() {
        return questionKind;
    }

    public void setQuestionKind(ClarificationKind questionKind) {
        this.questionKind = questionKind;
    }

    public String getQuestionContent() {
        return questionContent;
    }

    public void setQuestionContent(String questionContent) {
        this.questionContent = questionContent;
    }

    public String getAnswerContent() {
        return answerContent;
    }

    public void setAnswerContent(String answerContent) {
        this.answerContent = answerContent;
    }

    public ClarificationStatus getStatus() {
        return status;
    }

    public void setStatus(ClarificationStatus status) {
        this.status = status;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(Instant recordedAt) {
        this.recordedAt = recordedAt;
    }

    public Instant getAnsweredAt() {
        return answeredAt;
    }

    public void setAnsweredAt(Instant answeredAt) {
        this.answeredAt = answeredAt;
    }

    /** 是否仍待回答；已回答的追问不再接受回答。 */
    public boolean isAwaitingAnswer() {
        return status == ClarificationStatus.AWAITING_ANSWER;
    }
}
