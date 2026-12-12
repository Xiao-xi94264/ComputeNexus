package com.computenexus.dto;

import com.computenexus.domain.ApplicationSnapshot;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 算力申请详情：申请本身、经办人、算力租赁方案编号与适用快照。
 *
 * <p>批准金额在尚未批准时省略，调用方据「缺失」判断申请还未产生批准额度。
 * {@code snapshot} 是适用的方案和报价快照（修订序号最大的一版）：提交、重提与方案变更
 * 各留一版，审批记录与申请变更状态由随后的票补充；尚无快照的记录省略该字段。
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
        Instant recordedAt,
        ApplicationSnapshotView snapshot) {

    /**
     * 从申请记录与适用快照装配详情：提交响应与详情读取共用同一装配，保证响应同源。
     */
    public static ApplicationDetail from(ComputeApplication application, ApplicationSnapshot snapshot) {
        return new ApplicationDetail(application.getId(), application.getTeamId(), application.getProjectId(),
                application.getProjectName(), application.getApplicantAccountId(),
                application.getApplicantUsername(), application.getHandlerAccountId(), application.getOfferId(),
                application.getRequestedAmount(), application.getApprovedAmount(), application.getCurrency(),
                application.getRentalDurationHours(), application.getStatus(), application.getRecordedAt(),
                snapshot == null ? null : ApplicationSnapshotView.from(snapshot));
    }
}
