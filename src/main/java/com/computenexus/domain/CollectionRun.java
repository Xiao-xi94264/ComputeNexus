package com.computenexus.domain;

import java.time.Instant;

/**
 * 采集记录：一次自动采集的第三方平台、记录时间、结果状态及关联的算力租赁方案。
 *
 * <p>字段对应规格第 3 节的采集记录：编号、第三方平台、记录时间、状态、原因、算力租赁方案。
 * {@code platformName} 只在联查平台名称时填充，不落库；成功采集不写 {@code reason}，
 * {@code offerId} 指向本次登记报价所属的方案，采集失败记录（12 票）可能没有方案。
 */
public class CollectionRun {

    private Long id;

    private Long platformId;

    /** 第三方平台名称：读取时联查填充，供管理员核对来源。 */
    private String platformName;

    /** 记录时间：本次采集发生的时间。 */
    private Instant recordedAt;

    private CollectionRunStatus status;

    /** 原因：对采集结果的说明；成功采集保持为空，失败原因由 12 票落库。 */
    private String reason;

    /** 关联的算力租赁方案编号；平台级记录允许为空。 */
    private Long offerId;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getPlatformId() {
        return platformId;
    }

    public void setPlatformId(Long platformId) {
        this.platformId = platformId;
    }

    public String getPlatformName() {
        return platformName;
    }

    public void setPlatformName(String platformName) {
        this.platformName = platformName;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(Instant recordedAt) {
        this.recordedAt = recordedAt;
    }

    public CollectionRunStatus getStatus() {
        return status;
    }

    public void setStatus(CollectionRunStatus status) {
        this.status = status;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public Long getOfferId() {
        return offerId;
    }

    public void setOfferId(Long offerId) {
        this.offerId = offerId;
    }
}
