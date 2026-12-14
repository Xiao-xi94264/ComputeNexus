package com.computenexus.dto;

import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.domain.ExpenseStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 一笔算力申请及对应的费用登记状态。
 *
 * <p>{@code simulatedBusinessData} 取自所属团队的模拟业务数据标记（ADR 0026）：演示团队在每条记录上标注，
 * 普通团队恒为 false。标记只做标注，不改变状态、金额或分页口径。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RentalHistoryListItem(
        long applicationId,
        long teamId,
        long projectId,
        String projectName,
        long applicantAccountId,
        String applicantUsername,
        ComputeApplicationStatus status,
        BigDecimal requestedAmount,
        BigDecimal approvedAmount,
        String currency,
        Instant recordedAt,
        boolean simulatedBusinessData,
        ExpenseStatus expenseStatus) {

    @JsonProperty("expenseStatusLabel")
    public String expenseStatusLabel() {
        return expenseStatus == null ? "尚无费用登记" : null;
    }
}
