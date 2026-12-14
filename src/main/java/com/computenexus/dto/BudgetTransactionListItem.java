package com.computenexus.dto;

import com.computenexus.domain.BudgetChangeType;
import com.computenexus.domain.BudgetObject;
import com.computenexus.domain.BudgetTransaction;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 预算流水列表中的一条记录。
 *
 * <p>字段沿用团队预算规格第 3 节的预算流水：编号、操作编号、团队、项目、算力申请、预算对象、
 * 变动类型、变动前、变动后、记录时间。同一次预算变动由同一操作编号关联团队与项目两条记录，
 * 调用方按操作编号即可把两级变动合成一笔核对。
 *
 * @param transactionId     预算流水编号
 * @param operationNumber   操作编号，同一次变动的两条记录相同
 * @param teamId            所属团队编号
 * @param projectId         所属项目编号
 * @param computeApplicationId 触发的算力申请编号；由申请触发的变动有值
 * @param expenseId         触发的费用登记编号；结算与更正流水有值
 * @param expenseCorrectionId 触发的费用更正记录编号
 * @param budgetObject      本行对应的预算对象，团队或项目
 * @param changeType        变动类型，占用、释放、结算或更正
 * @param amountBefore      变动前该对象的占用或已确认支出
 * @param amountAfter       变动后该对象的占用或已确认支出
 * @param recordedAt        记录时间
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BudgetTransactionListItem(long transactionId,
                                        String operationNumber,
                                        long teamId,
                                        long projectId,
                                        Long computeApplicationId,
                                        Long expenseId,
                                        Long expenseCorrectionId,
                                        BudgetObject budgetObject,
                                        BudgetChangeType changeType,
                                        String currency,
                                        BigDecimal amountBefore,
                                        BigDecimal amountAfter,
                                        Instant recordedAt) {
    public static BudgetTransactionListItem of(BudgetTransaction transaction) {
        return new BudgetTransactionListItem(transaction.getId(), transaction.getOperationNumber(),
                transaction.getTeamId(), transaction.getProjectId(), transaction.getComputeApplicationId(),
                transaction.getExpenseId(), transaction.getExpenseCorrectionId(),
                transaction.getBudgetObject(), transaction.getChangeType(),
                transaction.getCurrency(), transaction.getAmountBefore(), transaction.getAmountAfter(), transaction.getRecordedAt());
    }
}
