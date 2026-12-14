package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.ExpenseAmountRules;
import com.computenexus.domain.BudgetChangeType;
import com.computenexus.domain.BudgetObject;
import com.computenexus.domain.BudgetTransaction;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.domain.Expense;
import com.computenexus.domain.ExpenseCorrection;
import com.computenexus.domain.ExpenseStatus;
import com.computenexus.domain.ProjectBudget;
import com.computenexus.domain.TeamBudget;
import com.computenexus.dto.ExpenseCorrectionRequest;
import com.computenexus.dto.ExpenseCorrectionResponse;
import com.computenexus.mapper.BudgetOccupationRepository;
import com.computenexus.mapper.BudgetTransactionRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import com.computenexus.mapper.ExpenseCorrectionRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

@Service
public class ExpenseCorrectionService {

    private final ExpenseAccessGuard expenseAccessGuard;
    private final ComputeApplicationRepository applicationRepository;
    private final ExpenseCorrectionRepository correctionRepository;
    private final BudgetOccupationRepository budgetRepository;
    private final BudgetTransactionRepository transactionRepository;
    private final ClockProvider clockProvider;

    public ExpenseCorrectionService(ExpenseAccessGuard expenseAccessGuard,
                                    ComputeApplicationRepository applicationRepository,
                                    ExpenseCorrectionRepository correctionRepository,
                                    BudgetOccupationRepository budgetRepository,
                                    BudgetTransactionRepository transactionRepository,
                                    ClockProvider clockProvider) {
        this.expenseAccessGuard = expenseAccessGuard;
        this.applicationRepository = applicationRepository;
        this.correctionRepository = correctionRepository;
        this.budgetRepository = budgetRepository;
        this.transactionRepository = transactionRepository;
        this.clockProvider = clockProvider;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CorrectionResult correct(String expenseIdRaw, ExpenseCorrectionRequest request, long accountId) {
        long expenseId = ExpenseAccessGuard.parseExpenseId(expenseIdRaw);
        Expense expense = expenseAccessGuard.requireOwner(expenseId, accountId);
        if (expense.getStatus() != ExpenseStatus.SETTLED) {
            throw new BizException(ErrorCode.EXPENSE_INVALID_TRANSITION, "费用登记尚未结算");
        }
        ComputeApplication application = applicationRepository.findById(expense.getApplicationId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "费用登记对应的算力申请不存在"));
        if (application.getStatus() != ComputeApplicationStatus.SETTLED) {
            throw new BizException(ErrorCode.EXPENSE_INVALID_TRANSITION, "算力申请尚未结算");
        }

        String rawOperationNumber = request.operationNumber();
        String operationNumber = requireText(rawOperationNumber == null ? null : rawOperationNumber.trim(),
                64, "操作编号");
        String reason = request.reason();

        // 团队锁同时串行化同一登记的历史读取和新差额写入。
        TeamBudget team = budgetRepository.lockTeamBudget(expense.getTeamId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "团队预算记录缺失"));
        BigDecimal originalAmount = expense.getActualAmount();
        Optional<ExpenseCorrection> previous = correctionRepository.findByExpenseIdAndOperationNumber(expenseId,
                operationNumber);
        BigDecimal amountAfter;
        try {
            amountAfter = ExpenseAmountRules.parsePositive(request.correctedAmount(), "更正后金额");
        } catch (BizException e) {
            if (previous.isPresent()) {
                throw operationConflict();
            }
            throw e;
        }
        if (previous.isPresent()) {
            ExpenseCorrection correction = previous.get();
            if (!correction.operationNumber().equals(operationNumber)
                    || correction.amountAfter().compareTo(amountAfter) != 0 || !correction.reason().equals(reason)) {
                throw operationConflict();
            }
            return new CorrectionResult(new ExpenseCorrectionResponse(originalAmount, correction), false);
        }

        requireText(reason, 500, "更正原因");
        BigDecimal amountBefore = originalAmount.add(correctionRepository.sumDifferences(expenseId));
        BigDecimal difference = amountAfter.subtract(amountBefore);
        if (difference.signum() == 0) {
            throw new BizException(ErrorCode.INVALID_AMOUNT, "更正后金额必须与当前金额不同");
        }

        if (difference.signum() > 0 && difference.compareTo(team.availableBudget()) > 0) {
            throw new BizException(ErrorCode.INSUFFICIENT_BUDGET, "团队可用预算不足");
        }
        ProjectBudget project = budgetRepository.lockProjectBudget(expense.getTeamId(), application.getProjectId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "项目预算记录缺失"));
        if (difference.signum() > 0 && difference.compareTo(project.remainingLimit()) > 0) {
            throw new BizException(ErrorCode.INSUFFICIENT_BUDGET, "项目剩余额度不足");
        }
        Instant now = clockProvider.now();
        try {
            ExpenseCorrection correction = correctionRepository.insert(expenseId, operationNumber, accountId,
                    amountBefore, amountAfter, difference, reason, now);
            if (budgetRepository.addToTeamConfirmedExpense(team.getId(), difference) != 1
                    || budgetRepository.addToProjectConfirmedExpense(project.getId(), difference) != 1) {
                throw new BizException(ErrorCode.INTERNAL_ERROR, "费用更正写入预算失败");
            }
            insertTransaction(expense, application, correction, BudgetObject.TEAM, team.getConfirmedExpense());
            insertTransaction(expense, application, correction, BudgetObject.PROJECT, project.getConfirmedExpense());
            return new CorrectionResult(new ExpenseCorrectionResponse(originalAmount, correction), true);
        } catch (DuplicateKeyException e) {
            // 预算流水的操作编号跨团队和各类操作唯一，撞号时回滚整次更正。
            throw operationConflict();
        }
    }

    private void insertTransaction(Expense expense, ComputeApplication application, ExpenseCorrection correction,
                                   BudgetObject object, BigDecimal confirmedBefore) {
        BudgetTransaction transaction = new BudgetTransaction(correction.operationNumber(), expense.getTeamId(),
                application.getProjectId(), application.getId(), expense.getId(), object, BudgetChangeType.CORRECTION,
                confirmedBefore, confirmedBefore.add(correction.difference()), correction.recordedAt());
        transaction.setExpenseCorrectionId(correction.correctionId());
        transactionRepository.insert(transaction);
    }

    private String requireText(String value, int maxLength, String label) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new BizException(ErrorCode.EXPENSE_CORRECTION_INVALID_INPUT, label + "为空或超出长度限制");
        }
        return value;
    }

    private BizException operationConflict() {
        return new BizException(ErrorCode.OPERATION_CONFLICT, "操作编号已用于另一笔操作或更正内容不同");
    }

    public record CorrectionResult(ExpenseCorrectionResponse response, boolean created) {
    }
}
