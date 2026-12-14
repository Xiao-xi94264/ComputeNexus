package com.computenexus.domain;

import org.springframework.data.annotation.Id;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 选型需求聚合根（Spring Data JDBC 实体）：保存用户条件及当前过程。
 *
 * <p>必须满足的条件与排序偏好按写入时的 JSON 结构保存与返回：条件的语义由
 * {@code RecommendationConditions} 解释，排序偏好的语义由
 * {@code RecommendationSortPreferences} 解释（03 票起），本类只负责保存原结构。
 * 记录时间在写入时确定，读取时原样返回。
 */
public class RecommendationRequest {

    @Id
    private Long id;

    /** 所属账号。本人查询按此列与编号一起限定范围。 */
    private Long accountId;

    /** 需求内容：用户对选型任务及使用条件的原始描述。 */
    private String content;

    /** 必须满足的条件，JSON 文本；未填写时为 null。 */
    private String mustSatisfyConditions;

    /** 排序偏好，JSON 文本；未填写时为 null。 */
    private String sortPreferences;

    /** 状态，列名由字段名派生为 status。 */
    private RecommendationRequestStatus status;

    /** 租用时长，按小时保存；未知时为 null。 */
    private BigDecimal rentalDurationHours;

    /** 预算金额；未知时为 null。 */
    private BigDecimal budgetAmount;

    /** 预算金额的币种；与预算金额同时填写或同时为空。 */
    private String currency;

    /** 当前条件对应的修订序号，首次提交为 0。 */
    private int revision;

    /** 记录时间。 */
    private Instant recordedAt;

    /**
     * 尚未明确、又会影响选型结果的关键信息，按追问顺序返回。
     *
     * <p>缺租用时长时无法计算预计总费用，缺预算金额或币种时无法判断预算符合，
     * 两者都会让推荐停在待补充（规格第 2 节）。条件的完整性由本方法统一判定，
     * 创建需求与接受回答后的重新判断共用同一口径。
     */
    public List<ClarificationKind> missingKeyInputs() {
        List<ClarificationKind> missing = new ArrayList<>();
        if (rentalDurationHours == null) {
            missing.add(ClarificationKind.RENTAL_DURATION);
        }
        if (budgetAmount == null || currency == null) {
            missing.add(ClarificationKind.BUDGET);
        }
        return List.copyOf(missing);
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getAccountId() {
        return accountId;
    }

    public void setAccountId(Long accountId) {
        this.accountId = accountId;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getMustSatisfyConditions() {
        return mustSatisfyConditions;
    }

    public void setMustSatisfyConditions(String mustSatisfyConditions) {
        this.mustSatisfyConditions = mustSatisfyConditions;
    }

    public String getSortPreferences() {
        return sortPreferences;
    }

    public void setSortPreferences(String sortPreferences) {
        this.sortPreferences = sortPreferences;
    }

    public RecommendationRequestStatus getStatus() {
        return status;
    }

    public void setStatus(RecommendationRequestStatus status) {
        this.status = status;
    }

    public BigDecimal getRentalDurationHours() {
        return rentalDurationHours;
    }

    public void setRentalDurationHours(BigDecimal rentalDurationHours) {
        this.rentalDurationHours = rentalDurationHours;
    }

    public BigDecimal getBudgetAmount() {
        return budgetAmount;
    }

    public void setBudgetAmount(BigDecimal budgetAmount) {
        this.budgetAmount = budgetAmount;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public int getRevision() {
        return revision;
    }

    public void setRevision(int revision) {
        this.revision = revision;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(Instant recordedAt) {
        this.recordedAt = recordedAt;
    }
}
