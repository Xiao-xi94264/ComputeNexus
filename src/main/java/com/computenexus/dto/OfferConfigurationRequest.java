package com.computenexus.dto;

/**
 * 管理员维护算力租赁方案的请求体：引用第三方平台与 GPU 型号，并给出卡数、配套配置、
 * 来源链接与官方租赁入口。
 *
 * <p>编号使用包装类型接收，缺省与越界都按入参不合法拒绝；入口状态不在请求中给出，
 * 由服务层按规格固定或保留。
 */
public class OfferConfigurationRequest {

    private Long platformId;

    private Long gpuModelId;

    private Integer gpuCount;

    private String configuration;

    private String sourceUrl;

    private String rentalEntryUrl;

    public Long getPlatformId() {
        return platformId;
    }

    public void setPlatformId(Long platformId) {
        this.platformId = platformId;
    }

    public Long getGpuModelId() {
        return gpuModelId;
    }

    public void setGpuModelId(Long gpuModelId) {
        this.gpuModelId = gpuModelId;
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
}
