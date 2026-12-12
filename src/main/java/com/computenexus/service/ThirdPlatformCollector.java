package com.computenexus.service;

/**
 * 第三方平台接入抽象：一种平台对应一个适配器实现，由适配器从该平台的官方来源读取
 * 公开的算力租赁方案与参考报价（ADR 0025：至少一家平台支持自动采集）。
 *
 * <p>本接口是采集的唯一接缝：内部采集接口只依赖本抽象，不绑定具体平台，也不发起任何
 * 外网请求；平台接入与选择由后续接入工作实现。适配器返回的
 * {@link QuoteCollectionResult} 由内部采集接口统一校验、登记与记录，适配器不直接写库。
 */
public interface ThirdPlatformCollector {

    /**
     * 对指定目标执行一次自动采集。
     *
     * @param target 采集目标：关联的方案与平台
     * @return 采集结果；来源链接、真实核验时间、计费明细及关联方案由内部采集接口统一处理
     */
    QuoteCollectionResult collect(QuoteCollectionTarget target);
}
