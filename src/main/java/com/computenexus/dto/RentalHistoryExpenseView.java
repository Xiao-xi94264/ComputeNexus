package com.computenexus.dto;

import com.computenexus.domain.ExpenseStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 团队租借记录详情中的费用结算结果：登记本身、费用明细、凭证、已保存的结算金额与更正轨迹。
 *
 * <p>确认金额等于登记的实际费用，当前金额等于确认金额加各笔有效差额，释放额度取结算时固化的值
 * （规格第 5 节）；三者只在已结算时有值，待费用确认与待修改的登记只返回登记金额与状态。
 * 更正不重写原结算的操作编号与释放额度，详情仍可按原记录重放。凭证对负责人与本人开放（规格第 4 节详情行）。
 *
 * <p>更正记录随本人费用结果返回，普通成员与负责人得到同一份（规格第 2 节「已结算」行、ADR 0023）；
 * 负责人专有的预算流水仍在详情顶层按查看范围裁剪。模拟业务数据由 {@link RentalHistoryDetail} 的顶层字段统一标注。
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
        BigDecimal currentAmount,
        BigDecimal releasedAmount,
        String operationNumber,
        Instant confirmedAt,
        List<ExpenseItemView> items,
        List<ExpenseEvidenceView> evidences,
        List<RentalHistoryExpenseCorrectionView> corrections) {
}
