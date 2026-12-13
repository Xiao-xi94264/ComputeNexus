package com.computenexus.dto;

/**
 * 算力申请取消请求体：取消原因（规格第 4 节 /cancellation 入参）。
 *
 * <p>未批准分支只有原因一项。已批准分支要求的「确认未租借」随 7-8 追加，
 * 本票不提前声明未使用的字段，以免调用方误以为本入口已接通获批取消。
 *
 * <p>原因按字符串接收再由服务层统一校验：缺失、空白或请求体为空一律 422
 * {@code INVALID_INPUT}，与拒绝、退回的强制口径一致（均须写入审批记录供回查）。
 */
public class ApplicationCancellationRequest {

    /** 取消原因：必填，随取消记录保存。 */
    private String reason;

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
