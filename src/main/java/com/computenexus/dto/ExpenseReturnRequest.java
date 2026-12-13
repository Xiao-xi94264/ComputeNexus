package com.computenexus.dto;

/**
 * 费用退回请求体：负责人退回待费用确认登记时保留的原因（规格第 4 节退回接口入参）。
 *
 * <p>退回人不来自请求体：以当前登录账号为准，且必须是所属团队负责人（规格第 1 节）。
 */
public class ExpenseReturnRequest {

    /** 退回原因：对凭证或金额问题给出的说明，退回时保留，重提后仍可回查。 */
    private String reason;

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
