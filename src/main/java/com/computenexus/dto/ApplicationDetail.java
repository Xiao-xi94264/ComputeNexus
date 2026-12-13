package com.computenexus.dto;

import com.computenexus.domain.ApplicationApprovalRecord;
import com.computenexus.domain.ApplicationChange;
import com.computenexus.domain.ApplicationSnapshot;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 算力申请详情：申请本身、经办人、算力租赁方案编号、适用快照、审批记录与申请变更。
 *
 * <p>批准金额在尚未批准时省略，调用方据「缺失」判断申请还未产生批准额度。
 * {@code snapshot} 是适用的方案和报价快照（未被变更引用或其变更已批准的最新一版）：提交、
 * 重提与方案变更各留一版，待审批或未通过的方案变更不顶掉现行快照；{@code approvalRecords} 是按记录时间与编号升序展开的审批操作历史
 * （规格第 4 节详情口径），尚无审批动作时为空列表；{@code changes} 是该申请的申请变更
 * （方案变更与追加预算审批），按记录时间与编号升序，尚无变更时省略。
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
        ApplicationSnapshotView snapshot,
        List<ApplicationApprovalRecordView> approvalRecords,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ApplicationChangeView> changes) {

    /**
     * 从申请记录与适用快照装配详情：提交响应与详情读取共用同一装配，保证响应同源。
     */
    public static ApplicationDetail from(ComputeApplication application, ApplicationSnapshot snapshot) {
        return from(application, snapshot, List.of(), List.of());
    }

    /**
     * 同一装配的完整形态：附带审批记录列表，供决策响应复用。
     */
    public static ApplicationDetail from(ComputeApplication application, ApplicationSnapshot snapshot,
                                         List<ApplicationApprovalRecord> approvalRecords) {
        return from(application, snapshot, approvalRecords, List.of());
    }

    /**
     * 同一装配的完整形态：附带审批记录与申请变更，供详情接口与变更决策响应复用。
     */
    public static ApplicationDetail from(ComputeApplication application, ApplicationSnapshot snapshot,
                                         List<ApplicationApprovalRecord> approvalRecords,
                                         List<ApplicationChange> changes) {
        return new ApplicationDetail(application.getId(), application.getTeamId(), application.getProjectId(),
                application.getProjectName(), application.getApplicantAccountId(),
                application.getApplicantUsername(), application.getHandlerAccountId(), application.getOfferId(),
                application.getRequestedAmount(), application.getApprovedAmount(), application.getCurrency(),
                application.getRentalDurationHours(), application.getStatus(), application.getRecordedAt(),
                snapshot == null ? null : ApplicationSnapshotView.from(snapshot),
                approvalRecords.stream().map(ApplicationApprovalRecordView::from).toList(),
                changes.stream().map(ApplicationChangeView::from).toList());
    }
}
