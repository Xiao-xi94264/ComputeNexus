package com.computenexus.dto;

/**
 * 申请变更提交请求：变动类型、追加金额与原因（规格第 4 节 changes 接口入参）。
 *
 * <p>追加金额按字符串接收，由服务层统一解析并给出 {@code INVALID_INPUT}，
 * 避免容器把格式错误变成默认错误页（沿用提交与重提的入参口径）。
 * 本票只受理追加预算类型，方案变更的配置字段由 7-9 追加。
 */
public class ApplicationChangeRequest {

    /** 变动类型：本票只接受 SUPPLEMENTAL_BUDGET。 */
    private String changeType;

    /** 追加金额：本次申请的额度差额，必须大于 0 且最多两位小数。 */
    private String supplementalAmount;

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

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
