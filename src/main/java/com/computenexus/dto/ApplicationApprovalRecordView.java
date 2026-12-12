package com.computenexus.dto;

import com.computenexus.domain.ApplicationApprovalRecord;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 审批记录视图：批准、退回、拒绝、取消共用的操作历史单行。
 *
 * <p>批准金额只在批准动作有值，其余动作省略；申请变更关联编号随 04 票接线，
 * 本票的申请审批恒为空并省略。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApplicationApprovalRecordView(
        long approvalRecordId,
        long applicationId,
        Long applicationChangeId,
        String operationNumber,
        String action,
        long approverAccountId,
        boolean ownerSelfReview,
        BigDecimal approvedAmount,
        String reason,
        Instant recordedAt) {

    public static ApplicationApprovalRecordView from(ApplicationApprovalRecord record) {
        return new ApplicationApprovalRecordView(record.getId(), record.getApplicationId(),
                record.getApplicationChangeId(), record.getOperationNumber(),
                record.getAction() == null ? null : record.getAction().name(),
                record.getApproverAccountId(), record.isOwnerSelfReview(),
                record.getApprovedAmount(), record.getReason(), record.getRecordedAt());
    }
}
