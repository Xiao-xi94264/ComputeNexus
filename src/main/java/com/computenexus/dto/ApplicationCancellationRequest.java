package com.computenexus.dto;

/**
 * 算力申请取消请求体：取消原因，已批准时另含负责人确认未租借（规格第 4 节 /cancellation 入参）。
 *
 * <p>未批准分支只看原因；已批准分支必须由所属团队负责人明确确认未发生租借，
 * 缺失或为否都按 422 {@code INVALID_INPUT} 拒绝。声明不是硬证据：库内已有费用登记或
 * 申请状态已过已批准时，仍按 {@code RENTAL_ALREADY_OCCURRED} 拒绝。
 *
 * <p>原因按字符串接收再由服务层统一校验：缺失、空白或请求体为空一律 422
 * {@code INVALID_INPUT}，与拒绝、退回的强制口径一致（均须写入审批记录供回查）。
 */
public class ApplicationCancellationRequest {

    /** 取消原因：必填，随取消记录保存。 */
    private String reason;

    /** 已批准取消时负责人确认未发生租借；未批准分支忽略。 */
    private Boolean confirmedNoRental;

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public Boolean getConfirmedNoRental() {
        return confirmedNoRental;
    }

    public void setConfirmedNoRental(Boolean confirmedNoRental) {
        this.confirmedNoRental = confirmedNoRental;
    }
}
