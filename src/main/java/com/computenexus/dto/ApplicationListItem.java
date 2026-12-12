package com.computenexus.dto;

import com.computenexus.domain.ComputeApplicationStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 团队申请列表项：调用者有权查看的一笔算力申请及当前状态。
 *
 * <p>字段取自算力申请与查询联表得到的项目名称、申请人用户名；
 * 方案和报价快照、审批记录与申请变更属于详情内容，留给随后的票补充。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApplicationListItem(
        long applicationId,
        long teamId,
        long projectId,
        String projectName,
        long applicantAccountId,
        String applicantUsername,
        ComputeApplicationStatus status,
        BigDecimal requestedAmount,
        String currency,
        Instant recordedAt) {
}
