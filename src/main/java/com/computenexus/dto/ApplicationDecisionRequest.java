package com.computenexus.dto;

/**
 * 算力申请决策请求体：动作与原因（规格第 4 节：批准或退回或拒绝、原因）。
 *
 * <p>字段名与动作取值为本票自定口径（规格第 5 节「自定，待复核」，经需求方确认）：
 * {@code action} 取 {@code APPROVE} / {@code RETURN} / {@code REJECT}；拒绝或退回时
 * {@code reason} 必填，缺失或空白按 422 INVALID_INPUT 返回。
 */
public class ApplicationDecisionRequest {

    /** 审批动作：APPROVE / RETURN / REJECT（CANCEL 由取消入口单独接线）。 */
    private String action;

    /** 原因：拒绝与退回必须记录。 */
    private String reason;

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
