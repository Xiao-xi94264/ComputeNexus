package com.computenexus.domain;

/**
 * 费用登记状态。取值沿用词汇表：待费用确认、待修改、已结算。
 *
 * <p>本票只读取状态，不实现流转；状态集合按规格第 2 节列全，
 * 供随后登记、退回、重提、确认与更正票沿用同一套取值。
 */
public enum ExpenseStatus {

    /** 待费用确认：实际费用已登记，仍待所属团队负责人确认或处理退回。 */
    PENDING_EXPENSE_CONFIRMATION,

    /** 待修改：被负责人退回后等待原登记人修改并重提。 */
    PENDING_REVISION,

    /** 已结算：负责人已确认当笔费用，团队与项目额度及预算流水已同步更新。 */
    SETTLED
}
