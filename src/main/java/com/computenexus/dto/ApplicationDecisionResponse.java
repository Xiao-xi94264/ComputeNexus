package com.computenexus.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;

/**
 * 算力申请决策响应：处理后的申请、本次审批记录与批准金额（规格第 4 节）。
 *
 * <p>批准金额在拒绝、退回时不产生，字段省略；处理后的申请沿用详情装配口径，
 * 不带快照（快照经详情接口读取）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApplicationDecisionResponse(
        ApplicationDetail application,
        ApplicationApprovalRecordView approvalRecord,
        BigDecimal approvedAmount) {
}
