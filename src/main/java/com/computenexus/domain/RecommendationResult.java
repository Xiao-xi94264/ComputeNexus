package com.computenexus.domain;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 推荐结果（一次筛选产生的候选行）：保存本次使用的方案、报价与费用结果。
 *
 * <p>预计总费用与币种随行保存，报价到期后回查仍能看到本次筛选依据，不必按当前报价重算。
 * 排序依据自 03 票起随行写入（逐项偏好的匹配结果与稳定顺序）；未满足的条件、待确认项
 * 与假设仍不写入，留给 05 票的解释与备选展示。
 *
 * <p>{@code gpuModelName}、{@code gpuCount}、{@code configuration}、{@code entryStatus} 与
 * {@code rentalEntryUrl} 是读取时联查方案得到的展示字段，不落本表；写入时忽略。
 */
public class RecommendationResult {

    private Long id;

    /** 所属选型需求。 */
    private Long recommendationRequestId;

    /** 本次筛选采用的算力租赁方案。 */
    private Long offerId;

    /** 本次筛选采用的参考报价。 */
    private Long quoteId;

    /** 本次筛选计算的预计总费用，保留两位小数。 */
    private BigDecimal estimatedTotalCost;

    /** 预计总费用的币种。 */
    private String currency;

    private RecommendationResultStatus status;

    /** 未满足的条件，JSON 文本；本票不写入。 */
    private String unmetConditions;

    /** 待确认项，JSON 文本；本票不写入。 */
    private String pendingItems;

    /** 排序依据，JSON 文本；03 票起随行写入。 */
    private String sortBasis;

    /** 假设，JSON 文本；本票不写入。 */
    private String assumptions;

    private Instant recordedAt;

    /** 展示字段：GPU 型号名称，读取时联查，不落本表。 */
    private String gpuModelName;

    /** 展示字段：卡数，读取时联查，不落本表。 */
    private int gpuCount;

    /** 展示字段：配套配置原文，读取时联查，不落本表。 */
    private String configuration;

    /** 展示字段：读取时的入口状态，可能已与筛选时不同。 */
    private OfferEntryStatus entryStatus;

    /** 展示字段：仅入口当前已确认可用时的官方租赁入口地址。 */
    private String rentalEntryUrl;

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

    public Long getOfferId() {
        return offerId;
    }

    public void setOfferId(Long offerId) {
        this.offerId = offerId;
    }

    public Long getQuoteId() {
        return quoteId;
    }

    public void setQuoteId(Long quoteId) {
        this.quoteId = quoteId;
    }

    public BigDecimal getEstimatedTotalCost() {
        return estimatedTotalCost;
    }

    public void setEstimatedTotalCost(BigDecimal estimatedTotalCost) {
        this.estimatedTotalCost = estimatedTotalCost;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public RecommendationResultStatus getStatus() {
        return status;
    }

    public void setStatus(RecommendationResultStatus status) {
        this.status = status;
    }

    public String getUnmetConditions() {
        return unmetConditions;
    }

    public void setUnmetConditions(String unmetConditions) {
        this.unmetConditions = unmetConditions;
    }

    public String getPendingItems() {
        return pendingItems;
    }

    public void setPendingItems(String pendingItems) {
        this.pendingItems = pendingItems;
    }

    public String getSortBasis() {
        return sortBasis;
    }

    public void setSortBasis(String sortBasis) {
        this.sortBasis = sortBasis;
    }

    public String getAssumptions() {
        return assumptions;
    }

    public void setAssumptions(String assumptions) {
        this.assumptions = assumptions;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(Instant recordedAt) {
        this.recordedAt = recordedAt;
    }

    public String getGpuModelName() {
        return gpuModelName;
    }

    public void setGpuModelName(String gpuModelName) {
        this.gpuModelName = gpuModelName;
    }

    public int getGpuCount() {
        return gpuCount;
    }

    public void setGpuCount(int gpuCount) {
        this.gpuCount = gpuCount;
    }

    public String getConfiguration() {
        return configuration;
    }

    public void setConfiguration(String configuration) {
        this.configuration = configuration;
    }

    public OfferEntryStatus getEntryStatus() {
        return entryStatus;
    }

    public void setEntryStatus(OfferEntryStatus entryStatus) {
        this.entryStatus = entryStatus;
    }

    public String getRentalEntryUrl() {
        return rentalEntryUrl;
    }

    public void setRentalEntryUrl(String rentalEntryUrl) {
        this.rentalEntryUrl = rentalEntryUrl;
    }
}
