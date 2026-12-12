package com.computenexus.domain;

/**
 * 算力申请状态。取值沿用词汇表：待审批、待修改、已批准、已拒绝、已取消、待费用确认、已结算。
 *
 * <p>本票只读取状态，不实现流转；状态集合按规格第 2 节列全，
 * 供随后提交、审批、取消与费用票沿用同一套取值。
 */
public enum ComputeApplicationStatus {

    /** 待审批：已提交，尚待所属团队负责人处理。 */
    PENDING_APPROVAL,

    /** 待修改：被退回后等待原申请人更新并再次提交。 */
    PENDING_REVISION,

    /** 已批准：负责人已批准并按批准金额占用预算。 */
    APPROVED,

    /** 已拒绝：负责人结束本次申请，不占用预算。 */
    REJECTED,

    /** 已取消：申请人取消，或成员关系失效时终止。 */
    CANCELLED,

    /** 待费用确认：实际费用已登记，仍待负责人确认。 */
    PENDING_EXPENSE_CONFIRMATION,

    /** 已结算：负责人已确认费用，预算同步结算。 */
    SETTLED
}
