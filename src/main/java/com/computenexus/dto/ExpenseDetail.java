package com.computenexus.dto;

import com.computenexus.domain.ExpenseStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 费用登记读取结果：登记本身、登记人、实际费用、状态、关联凭证与模拟业务数据标记。
 *
 * <p>原确认金额、当前金额、费用更正记录与预算流水关联由随后的确认与更正票补入本结构；
 * 本票只返回已持久化的登记与凭证。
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
        List<ExpenseEvidenceView> evidences) {
}
