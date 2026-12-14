package com.computenexus.service;

/**
 * 采集目标：一次自动采集针对的算力租赁方案及其所属第三方平台。
 *
 * <p>由内部采集接口在调用适配器前组装，适配器据此从对应平台的官方来源读取公开数据。
 *
 * @param offerId        算力租赁方案编号
 * @param platformId     第三方平台编号
 * @param platformName   第三方平台名称
 * @param gpuCount       方案卡数
 * @param offerSourceUrl 方案来源链接：第三方平台的方案公开页面
 */
public record QuoteCollectionTarget(long offerId,
                                    long platformId,
                                    String platformName,
                                    int gpuCount,
                                    String offerSourceUrl) {
}
