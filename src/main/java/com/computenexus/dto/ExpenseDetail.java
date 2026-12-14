package com.computenexus.dto;

import com.computenexus.domain.ExpenseCorrection;
import com.computenexus.domain.ExpenseStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 费用登记读取结果：登记本身、登记人、实际费用、状态、退回原因、费用明细、关联凭证与模拟业务数据标记。
 *
 * <p>实际费用等于 {@code items} 的合计；提交、退回与重提入口写入后回读同一结构，
 * 使各入口响应与读取接口同源。退回原因只在登记被退回过时有值，重提后保留退回记录。
 * 原登记人对应首次登记，历史登记无法确认时省略。登记人对应最近一次提交或重提。
 * 已结算登记另附原确认金额、当前金额与费用更正记录。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ExpenseDetail(
        long expenseId,
        long applicationId,
        long registrarAccountId,
        String registrarUsername,
        Long originalRegistrarAccountId,
        String currency,
        BigDecimal actualAmount,
        ExpenseStatus status,
        String returnReason,
        Instant recordedAt,
        boolean simulatedBusinessData,
        List<ExpenseItemView> items,
        List<ExpenseEvidenceView> evidences,
        BigDecimal originalConfirmedAmount,
        BigDecimal currentAmount,
        List<ExpenseCorrection> corrections) {
}
