package com.computenexus.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;

/**
 * 算力申请取消响应：处理后的申请、本次取消记录与释放金额（规格第 4 节
 * 「200，已取消申请及释放金额」）。
 *
 * <p>释放金额单独成字段而不复用决策响应的 {@code approvedAmount}：取消不产生批准额度，
 * 只说明本次释放了多少占用。未批准申请原先没有占用，因此本分支恒为 {@code 0.00}；
 * 获批取消（7-8）沿用同一字段返回实际释放的批准金额。
 *
 * <p>处理后的申请沿用详情装配口径并附带该申请的全部审批记录，使取消后无需再查详情
 * 即可核对取消原因与此前的退回、拒绝记录。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApplicationCancellationResponse(
        ApplicationDetail application,
        ApplicationApprovalRecordView cancellationRecord,
        BigDecimal releasedAmount) {
}
