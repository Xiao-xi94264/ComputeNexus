package com.computenexus.domain;

/**
 * 算力租赁方案：第三方平台提供的 GPU 型号、卡数、配套配置、来源链接和官方租赁入口。
 *
 * <p>公开查询只读取展示所需字段。平台名称与 GPU 型号名称来自联查，便于一次查询组装响应；
 * {@code latestQuote} 是查询时带出的最新参考报价，不是持久化字段，
 * 方案本身可以有多条按核验时间排列的报价。
 */
public class Offer {

    private Long id;

    private String platformName;

    private String gpuModelName;

    private int gpuCount;

    private String configuration;

    /** 方案来源链接：第三方平台的官方页面地址。 */
    private String sourceUrl;

    /** 官方租赁入口地址。是否公开由入口状态决定。 */
    private String rentalEntryUrl;

    private OfferEntryStatus entryStatus;

    /** 最新一条参考报价；尚未登记过成功报价时为空。 */
    private ReferenceQuote latestQuote;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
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

    public ReferenceQuote getLatestQuote() {
        return latestQuote;
    }

    public void setLatestQuote(ReferenceQuote latestQuote) {
        this.latestQuote = latestQuote;
    }
}
