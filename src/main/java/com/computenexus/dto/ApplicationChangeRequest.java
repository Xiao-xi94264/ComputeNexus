package com.computenexus.dto;

/**
 * 申请变更提交请求：变动类型、变更后的方案或追加金额与原因（规格第 4 节 changes 接口入参）。
 *
 * <p>金额与方案编号按字符串接收，由服务层统一解析并给出 {@code INVALID_INPUT}，
 * 避免容器把格式错误变成默认错误页（沿用提交与重提的入参口径）。
 * 追加预算（SUPPLEMENTAL_BUDGET）携带追加金额；方案变更（OFFER_CHANGE）携带变更后的
 * 方案编号，两类互斥：携带对方类型的专属字段按 {@code INVALID_INPUT} 拒绝。
 */
public class ApplicationChangeRequest {

    /** 变动类型：SUPPLEMENTAL_BUDGET 追加预算审批，OFFER_CHANGE 方案变更。 */
    private String changeType;

    /** 追加金额：本次申请的额度差额，必须大于 0 且最多两位小数；仅追加预算类型携带。 */
    private String supplementalAmount;

    /** 变更后的方案编号：必须是已登记的算力租赁方案；仅方案变更类型携带。 */
    private String offerId;

    /** 原因：提交本次变更的说明，必填。 */
    private String reason;

    public String getChangeType() {
        return changeType;
    }

    public void setChangeType(String changeType) {
        this.changeType = changeType;
    }

    public String getSupplementalAmount() {
        return supplementalAmount;
    }

    public void setSupplementalAmount(String supplementalAmount) {
        this.supplementalAmount = supplementalAmount;
    }

    public String getOfferId() {
        return offerId;
    }

    public void setOfferId(String offerId) {
        this.offerId = offerId;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
