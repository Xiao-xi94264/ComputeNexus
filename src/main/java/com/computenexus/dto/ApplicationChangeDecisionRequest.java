package com.computenexus.dto;

/**
 * 申请变更决策请求：批准、拒绝或取消，以及原因（规格第 4 节变更 decisions 接口入参）。
 *
 * <p>退回不属于变更的处理结果：规格第 4 节只列出批准、拒绝与取消三种动作。
 */
public class ApplicationChangeDecisionRequest {

    /** 动作：APPROVE、REJECT 或 CANCEL。 */
    private String action;

    /** 原因：拒绝与取消必填，批准可选。 */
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
