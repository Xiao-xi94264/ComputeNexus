package com.computenexus.domain;

import java.util.Objects;

/**
 * 算力租赁方案的配置维护模型：第三方平台、GPU 型号、卡数、配套配置、来源链接与官方租赁入口。
 *
 * <p>公开查询使用 {@link Offer}（含平台与型号名称、最新报价）；本类承载维护接口需要写入的
 * 引用编号与字段，避免把只读展示字段混进写入路径。表结构沿用 V6 的 {@code offer}，不新增迁移。
 *
 * <p>06 票的配置接口不由请求指定 {@code entryStatus}：新建固定为尚未确认可用，更新按规格 2.3、
 * 第 4 节处理地址变更后的回落，其余情况保留原状态。13 票的入口核对接口把本类作为当前入口记录读入，
 * 再按 {@link OfferEntryStatus#canTransitionTo(OfferEntryStatus)} 校验请求状态，写入时只改
 * 入口状态与入口地址两列。{@code rentalEntryUrl} 允许为空：入口地址尚未提供的方案仍是一条待核验
 * 配置，公开查询只暴露入口状态（V6 的 {@code rental_entry_url} 本就可空）。
 */
public class OfferConfiguration {

    private Long id;

    private long platformId;

    private long gpuModelId;

    private int gpuCount;

    /** 配套配置：CPU、内存、存储等条件。 */
    private String configuration;

    /** 方案来源链接：第三方平台的官方页面地址。 */
    private String sourceUrl;

    /** 官方租赁入口地址。是否公开由入口状态决定。 */
    private String rentalEntryUrl;

    private OfferEntryStatus entryStatus;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public long getPlatformId() {
        return platformId;
    }

    public void setPlatformId(long platformId) {
        this.platformId = platformId;
    }

    public long getGpuModelId() {
        return gpuModelId;
    }

    public void setGpuModelId(long gpuModelId) {
        this.gpuModelId = gpuModelId;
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

    public String getSourceUrl() {
        return sourceUrl;
    }

    public void setSourceUrl(String sourceUrl) {
        this.sourceUrl = sourceUrl;
    }

    public String getRentalEntryUrl() {
        return rentalEntryUrl;
    }

    public void setRentalEntryUrl(String rentalEntryUrl) {
        this.rentalEntryUrl = rentalEntryUrl;
    }

    public OfferEntryStatus getEntryStatus() {
        return entryStatus;
    }

    public void setEntryStatus(OfferEntryStatus entryStatus) {
        this.entryStatus = entryStatus;
    }

    /**
     * 地址变更后的入口状态：仅已确认可用的入口在地址变化后回到尚未确认可用，
     * 尚未确认可用与已确认失效保留原值（规格 2.3 与第 4 节只规定已确认可用的回落）。
     *
     * @param newRentalEntryUrl 本次提交的入口地址，允许为空
     * @return 本次更新应写入的入口状态
     */
    public OfferEntryStatus entryStatusAfterEntryUrlChange(String newRentalEntryUrl) {
        if (entryStatus == OfferEntryStatus.CONFIRMED_AVAILABLE
                && !Objects.equals(rentalEntryUrl, newRentalEntryUrl)) {
            return OfferEntryStatus.UNCONFIRMED;
        }
        return entryStatus;
    }
}
