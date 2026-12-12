package com.computenexus.domain;

/**
 * 采集记录的状态。成功采集在 11 票登记；失败状态与失败原因的落库由 12 票补充。
 */
public enum CollectionRunStatus {

    /** 采集成功：本次已登记参考报价，并保存对应成功采集记录（11 票）。 */
    SUCCESS,

    /** 采集失败：本次未登记参考报价，失败原因落库，可经管理员采集记录查询回查（12 票）。 */
    FAILED
}
