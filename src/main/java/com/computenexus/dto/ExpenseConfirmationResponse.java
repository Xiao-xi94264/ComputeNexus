package com.computenexus.dto;

import com.computenexus.domain.ExpenseStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.util.List;

/**
 * 费用确认结果：确认金额、释放额度与本次结算的预算流水关联（规格第 4 节确认接口成功返回）。
 *
 * <p>确认金额等于登记的实际费用；释放额度等于该申请的剩余占用（批准额度）减去确认金额，
 * 也就是本次结算后团队可用预算与项目剩余额度合计恢复的金额（规格第 5 节）。
 *
 * <p>流水两行为同一次结算的团队与项目记录，共用 {@code operationNumber}，并都带本次费用登记编号；
 * 每行的变动前、变动后是该预算对象的已占用预算，结算后减少该申请的剩余占用（该预算对象上
 * 只有这一笔占用时即为 0.00），已确认支出的增加额在预算查询中核对。
 * 同一操作编号重放时返回同一组流水与同一组金额，不重新写入。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ExpenseConfirmationResponse(long expenseId,
                                          long applicationId,
                                          ExpenseStatus status,
                                          String currency,
                                          BigDecimal confirmedAmount,
                                          BigDecimal releasedAmount,
                                          String operationNumber,
                                          List<BudgetTransactionListItem> budgetTransactions) {
}
