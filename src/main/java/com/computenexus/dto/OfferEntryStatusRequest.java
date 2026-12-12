package com.computenexus.dto;

/**
 * 管理员核对官方租赁入口的请求体：本次核对的入口状态、被核对的入口地址与核对所用的来源链接。
 *
 * <p>状态用字符串接收，由服务层解析：缺失或取值不属于词汇表「入口状态」时按入参不合法拒绝，
 * 便于与「流转不被允许」区分成 400 与 409。
 *
 * <p>{@code rentalEntryUrl} 可省略：此时沿用库内已记录的入口地址，只改状态；提供时必须是合规的
 * 公开页面地址。{@code sourceUrl} 是本次核对所依据的公开页面，必填且只做校验，不写入方案记录
 * （方案自身的来源链接由 06 票的配置接口维护；本接口只改入口两列）。
 */
public class OfferEntryStatusRequest {

    private String entryStatus;

    private String rentalEntryUrl;

    private String sourceUrl;

    public String getEntryStatus() {
        return entryStatus;
    }

    public void setEntryStatus(String entryStatus) {
        this.entryStatus = entryStatus;
    }

    public String getRentalEntryUrl() {
        return rentalEntryUrl;
    }

    public void setRentalEntryUrl(String rentalEntryUrl) {
        this.rentalEntryUrl = rentalEntryUrl;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public void setSourceUrl(String sourceUrl) {
        this.sourceUrl = sourceUrl;
    }
}
