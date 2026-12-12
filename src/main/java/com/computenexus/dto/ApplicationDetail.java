package com.computenexus.dto;

import com.computenexus.domain.ComputeApplicationStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 算力申请详情：申请本身、经办人与算力租赁方案编号。
 *
 * <p>批准金额在尚未批准时省略，调用方据「缺失」判断申请还未产生批准额度。
 * 方案和报价快照、审批记录与申请变更状态由随后的票补充；
 * 本票只返回申请记录本身以及查询联表得到的项目名称、申请人用户名。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApplicationDetail(
        long applicationId,
        long teamId,
        long projectId,
        String projectName,
        long applicantAccountId,
        String applicantUsername,
        long handlerAccountId,
        long offerId,
        BigDecimal requestedAmount,
        BigDecimal approvedAmount,
        String currency,
        BigDecimal rentalDurationHours,
        ComputeApplicationStatus status,
        Instant recordedAt) {
}
