package com.computenexus.dto;

import com.computenexus.domain.ComputeApplicationStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 团队租借记录详情：算力申请、适用快照、审批记录、费用结算结果与关联预算流水。
 *
 * <p>快照取该申请的适用版本（未被变更引用或其变更已批准的最新一版），内容始终来自提交时保存的
 * 落库值，后续方案配置与报价更新不改变它（ADR 0018）。审批记录按记录时间与编号升序展开。
 *
 * <p>尚无费用登记时 {@code expense} 省略，由 {@code expenseStatusLabel} 给出「尚无费用登记」；
 * 已有登记时该标记省略。预算流水只对所属团队负责人返回：普通成员按规格第 4 节只得到本人费用结果，
 * 该字段整体省略；负责人恒得到该字段，没有流水时为空数组，调用方据字段是否存在判断是否按负责人范围查看。
 *
 * <p>{@code simulatedBusinessData} 取所属团队的模拟业务数据标记（ADR 0026），与列表及费用登记同源。
 * 它只标注演示数据，{@code snapshot} 仍原样返回提交时保存的公开报价来源与核验时间。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RentalHistoryDetail(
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
        boolean simulatedBusinessData,
        ApplicationSnapshotView snapshot,
        List<ApplicationApprovalRecordView> approvalRecords,
        RentalHistoryExpenseView expense,
        List<BudgetTransactionListItem> budgetTransactions) {

    @JsonProperty("expenseStatusLabel")
    public String expenseStatusLabel() {
        return expense == null ? "尚无费用登记" : null;
    }
}
