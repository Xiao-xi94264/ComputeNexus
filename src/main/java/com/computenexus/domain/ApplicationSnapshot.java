package com.computenexus.domain;

import org.springframework.data.annotation.Id;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * 方案和报价快照：提交算力申请时保存的原始依据（ADR 0018）。
 *
 * <p>第三方平台、GPU 型号、配套配置与计费明细都按提交当时的值保存，
 * 后续方案配置或报价更新不改变快照内容。来源链接与核验时间属于快照引用的参考报价；
 * 申请金额与租用时长与申请本体一致，重复保存使快照可独立还原提交依据。
 *
 * <p>修订序号从 1 开始：初次提交为 1，重提与方案变更递增；适用快照是修订序号最大的一版。
 * 预计总费用在估算完整时有值；费用不全时保存已知费用与待确认项，
 * 此时预计总费用为空。待确认项的落库编解码集中在本类：词表为固定中文短语，不含逗号。
 */
public class ApplicationSnapshot {

    /** 待确认项落库时的分隔符，编解码只在此处出现一次。 */
    private static final String PENDING_ITEMS_SEPARATOR = ",";

    @Id
    private Long id;

    /** 关联的算力申请。 */
    private Long applicationId;

    /** 算力租赁方案编号，供回查；配置内容以快照各列为准。 */
    private Long offerId;

    /** 提交当时的第三方平台名称。 */
    private String platformName;

    /** 提交当时的 GPU 型号名称。 */
    private String gpuModelName;

    /** 提交当时的卡数。 */
    private Integer gpuCount;

    /** 提交当时的配套配置文本。 */
    private String configuration;

    /** 租用时长，按小时保存。 */
    private BigDecimal rentalDurationHours;

    /** 计费明细币种，取报价币种。 */
    private String currency;

    /** 计费方式。 */
    private String billingMode;

    /** 计费单价。 */
    private BigDecimal unitPrice;

    /** 固定费用；报价未登记时保持缺失。 */
    private BigDecimal fixedFee;

    /** 计费用量；报价未登记时保持缺失。 */
    private BigDecimal billingQuantity;

    /** 必收项；报价未登记时保持缺失。 */
    private BigDecimal mandatoryFee;

    /** 来源链接：报价的核对来源。 */
    private String sourceUrl;

    /** 核验时间：报价有效期从该时间起算。 */
    private Instant verifiedAt;

    /** 申请金额：与申请本体的申请金额一致。 */
    private BigDecimal requestedAmount;

    /** 修订序号：同一算力申请内的快照版本次序，从 1 开始。 */
    private Integer revision;

    /** 预计总费用：估算完整时有值。 */
    private BigDecimal estimatedTotalCost;

    /** 已知费用：费用不全时保存现有信息能够计算的部分。 */
    private BigDecimal knownCost;

    /** 待确认项：费用不全时保存缺失的必要信息，各词以逗号连接。 */
    private String pendingItems;

    /** 记录时间。 */
    private Instant recordedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getApplicationId() {
        return applicationId;
    }

    public void setApplicationId(Long applicationId) {
        this.applicationId = applicationId;
    }

    public Long getOfferId() {
        return offerId;
    }

    public void setOfferId(Long offerId) {
        this.offerId = offerId;
    }

    public String getPlatformName() {
        return platformName;
    }

    public void setPlatformName(String platformName) {
        this.platformName = platformName;
    }

    public String getGpuModelName() {
        return gpuModelName;
    }

    public void setGpuModelName(String gpuModelName) {
        this.gpuModelName = gpuModelName;
    }

    public Integer getGpuCount() {
        return gpuCount;
    }

    public void setGpuCount(Integer gpuCount) {
        this.gpuCount = gpuCount;
    }

    public String getConfiguration() {
        return configuration;
    }

    public void setConfiguration(String configuration) {
        this.configuration = configuration;
    }

    public BigDecimal getRentalDurationHours() {
        return rentalDurationHours;
    }

    public void setRentalDurationHours(BigDecimal rentalDurationHours) {
        this.rentalDurationHours = rentalDurationHours;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public String getBillingMode() {
        return billingMode;
    }

    public void setBillingMode(String billingMode) {
        this.billingMode = billingMode;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public void setUnitPrice(BigDecimal unitPrice) {
        this.unitPrice = unitPrice;
    }

    public BigDecimal getFixedFee() {
        return fixedFee;
    }

    public void setFixedFee(BigDecimal fixedFee) {
        this.fixedFee = fixedFee;
    }

    public BigDecimal getBillingQuantity() {
        return billingQuantity;
    }

    public void setBillingQuantity(BigDecimal billingQuantity) {
        this.billingQuantity = billingQuantity;
    }

    public BigDecimal getMandatoryFee() {
        return mandatoryFee;
    }

    public void setMandatoryFee(BigDecimal mandatoryFee) {
        this.mandatoryFee = mandatoryFee;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public void setSourceUrl(String sourceUrl) {
        this.sourceUrl = sourceUrl;
    }

    public Instant getVerifiedAt() {
        return verifiedAt;
    }

    public void setVerifiedAt(Instant verifiedAt) {
        this.verifiedAt = verifiedAt;
    }

    public BigDecimal getRequestedAmount() {
        return requestedAmount;
    }

    public void setRequestedAmount(BigDecimal requestedAmount) {
        this.requestedAmount = requestedAmount;
    }

    public Integer getRevision() {
        return revision;
    }

    public void setRevision(Integer revision) {
        this.revision = revision;
    }

    public BigDecimal getEstimatedTotalCost() {
        return estimatedTotalCost;
    }

    public void setEstimatedTotalCost(BigDecimal estimatedTotalCost) {
        this.estimatedTotalCost = estimatedTotalCost;
    }

    public BigDecimal getKnownCost() {
        return knownCost;
    }

    public void setKnownCost(BigDecimal knownCost) {
        this.knownCost = knownCost;
    }

    public String getPendingItems() {
        return pendingItems;
    }

    public void setPendingItems(String pendingItems) {
        this.pendingItems = pendingItems;
    }

    /**
     * 按落库分隔符连接待确认项；列表为空时落库为空，详情按缺失返回。
     */
    public static String pendingItemsText(List<String> items) {
        if (items == null || items.isEmpty()) {
            return null;
        }
        return String.join(PENDING_ITEMS_SEPARATOR, items);
    }

    /**
     * 还原待确认项列表；未落库或落库为空时返回空，不出缺失项。
     */
    public List<String> pendingItemList() {
        if (pendingItems == null || pendingItems.isBlank()) {
            return null;
        }
        return Arrays.stream(pendingItems.split(PENDING_ITEMS_SEPARATOR)).toList();
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(Instant recordedAt) {
        this.recordedAt = recordedAt;
    }
}
