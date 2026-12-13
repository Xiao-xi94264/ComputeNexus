package com.computenexus.dto;

import com.computenexus.domain.ExpenseStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 费用登记读取结果：登记本身、登记人、实际费用、状态、费用明细、关联凭证与模拟业务数据标记。
 *
 * <p>实际费用等于 {@code items} 的合计；提交入口写入后回读同一结构，使提交响应与读取接口同源。
 * 原确认金额、当前金额、费用更正记录与预算流水关联由随后的确认与更正票补入本结构。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ExpenseDetail(
        long expenseId,
        long applicationId,
        long registrarAccountId,
        String registrarUsername,
        String currency,
        BigDecimal actualAmount,
        ExpenseStatus status,
        Instant recordedAt,
        boolean simulatedBusinessData,
        List<ExpenseItemView> items,
        List<ExpenseEvidenceView> evidences) {
}
