package com.computenexus.domain;

/**
 * 算力申请的审批动作。取值沿用规格第 2.1 节与第 4 节：批准、退回、拒绝；
 * 取消（CANCEL）供已批准与待费用确认申请的取消入口沿用同一套取值。
 *
 * <p>本票只实现拒绝（REJECT）分支；批准（APPROVE）与退回（RETURN）由随后的票在
 * 同一决策入口接线，接口契约自本票固定。
 */
public enum ApplicationDecisionAction {

    /** 批准：按申请金额校验并占用预算，转为已批准。 */
    APPROVE,

    /** 退回：记录原因，转为待修改。 */
    RETURN,

    /** 拒绝：记录原因，转为已拒绝，预算保持原值。 */
    REJECT,

    /** 取消：转为已取消，已批准申请在同一事务中释放额度。 */
    CANCEL
}
