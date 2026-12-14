package com.computenexus.dto;

import com.computenexus.domain.ExpenseStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 团队租借记录详情中的费用结算结果：登记本身、费用明细、凭证与已保存的结算金额。
 *
 * <p>确认金额等于登记的实际费用，释放额度取结算时固化的值（规格第 5 节）；两者只在已结算时有值，
 * 待费用确认与待修改的登记只返回登记金额与状态。凭证对负责人与本人开放（规格第 4 节详情行）。
 *
 * <p>费用更正记录与模拟业务数据标记不属于本视图：前者随更正回查票接入；后者由所属
 * {@link RentalHistoryDetail} 的顶层字段统一标注，本视图不重复返回。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RentalHistoryExpenseView(
        long expenseId,
        long applicationId,
        long registrarAccountId,
        String registrarUsername,
        String currency,
        BigDecimal actualAmount,
        ExpenseStatus status,
        String returnReason,
        Instant recordedAt,
        BigDecimal confirmedAmount,
        BigDecimal releasedAmount,
        String operationNumber,
        Instant confirmedAt,
        List<ExpenseItemView> items,
        List<ExpenseEvidenceView> evidences) {
}
