package com.computenexus.dto;

/**
 * 费用确认请求体：本次结算的操作编号（规格第 4 节 /confirmation 入参）。
 *
 * <p>操作编号由调用方给出，用于把同一笔确认的团队与项目两条预算流水关联起来，并作为
 * 重复请求的定位依据：同一编号重放返回原结果，不重复结算。缺失、空白或超过列宽按
 * 结构性输入问题返回 400 {@code INVALID_INPUT}。
 *
 * <p>确认人只来自会话，不由请求体指定（规格第 1 节：确认由所属团队负责人办理）。
 */
public class ExpenseConfirmationRequest {

    /** 结算操作编号：必填，随费用登记与两条预算流水保存。 */
    private String operationNumber;

    public String getOperationNumber() {
        return operationNumber;
    }

    public void setOperationNumber(String operationNumber) {
        this.operationNumber = operationNumber;
    }
}
