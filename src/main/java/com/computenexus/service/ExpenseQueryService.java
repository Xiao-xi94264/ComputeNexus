package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Expense;
import com.computenexus.domain.ExpenseCorrection;
import com.computenexus.domain.ExpenseEvidence;
import com.computenexus.domain.ExpenseItem;
import com.computenexus.domain.ExpenseStatus;
import com.computenexus.dto.ExpenseDetail;
import com.computenexus.dto.ExpenseEvidenceView;
import com.computenexus.dto.ExpenseItemView;
import com.computenexus.mapper.ExpenseCorrectionRepository;
import com.computenexus.mapper.ExpenseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * 费用登记读取。
 *
 * <p>读取范围沿用算力申请的归属判定（见 {@link ApplicationViewScope}）：申请人与所属团队负责人
 * 可读取该申请下的费用登记与凭证；其他成员与跨团队身份按不可见处理。
 *
 * <p>申请不存在、申请超出查看范围与该申请尚无费用登记返回同一结果，
 * 调用方无法据响应区分三种情况，也不会因响应差异推断他人申请或登记是否存在。
 */
@Service
public class ExpenseQueryService {

    private static final String EXPENSE_NOT_FOUND_MESSAGE = "费用登记不存在";

    private final ExpenseRepository expenseRepository;

    private final ExpenseCorrectionRepository correctionRepository;

    private final ApplicationViewScope applicationViewScope;

    public ExpenseQueryService(ExpenseRepository expenseRepository, ExpenseCorrectionRepository correctionRepository,
                               ApplicationViewScope applicationViewScope) {
        this.expenseRepository = expenseRepository;
        this.correctionRepository = correctionRepository;
        this.applicationViewScope = applicationViewScope;
    }

    /**
     * 读取一笔算力申请下的费用登记。
     *
     * @param applicationIdRaw 路径中的算力申请编号；非正整数一律按不可见处理
     * @param accountId        当前登录账号编号，只用于限定范围，不能由请求指定
     * @throws BizException 费用登记不存在、申请不存在或超出查看范围时返回
     *                      {@link ErrorCode#EXPENSE_NOT_FOUND}
     */
    @Transactional(readOnly = true)
    public ExpenseDetail getExpense(String applicationIdRaw, long accountId) {
        Expense expense = expenseRepository.findByApplicationId(parseApplicationId(applicationIdRaw))
                .orElseThrow(this::expenseNotFound);
        if (!applicationViewScope.canView(expense.getTeamId(), expense.getApplicantAccountId(), accountId)) {
            throw expenseNotFound();
        }
        return detailOf(expense);
    }

    /**
     * 按已读出的费用登记组装详情：明细与凭证都按登记顺序返回。
     *
     * <p>提交入口在同一事务内写入后回读本方法，使提交的 201 响应与读取接口的 200 响应同源，
     * 不出现两处各拼一份字段的机会。
     */
    public ExpenseDetail detailOf(Expense expense) {
        List<ExpenseItemView> items = expenseRepository.findItemsByExpenseId(expense.getId()).stream()
                .map(this::toItemView)
                .toList();
        List<ExpenseEvidenceView> evidences = expenseRepository.findEvidencesByExpenseId(expense.getId()).stream()
                .map(this::toEvidenceView)
                .toList();
        boolean settled = expense.getStatus() == ExpenseStatus.SETTLED;
        BigDecimal originalAmount = settled ? expense.getActualAmount() : null;
        List<ExpenseCorrection> corrections = settled ? correctionRepository.findByExpenseId(expense.getId()) : null;
        BigDecimal currentAmount = settled
                ? corrections.stream().map(ExpenseCorrection::difference).reduce(originalAmount, BigDecimal::add)
                : null;
        return new ExpenseDetail(expense.getId(), expense.getApplicationId(), expense.getRegistrarAccountId(),
                expense.getRegistrarUsername(), expense.getOriginalRegistrarAccountId(),
                expense.getCurrency(), expense.getActualAmount(),
                expense.getStatus(), expense.getReturnReason(), expense.getRecordedAt(),
                expense.isSimulatedBusinessData(), items, evidences, originalAmount, currentAmount, corrections);
    }

    private ExpenseItemView toItemView(ExpenseItem item) {
        return new ExpenseItemView(item.getId(), item.getName(), item.getAmount());
    }

    private ExpenseEvidenceView toEvidenceView(ExpenseEvidence evidence) {
        return new ExpenseEvidenceView(evidence.getId(), evidence.getEvidenceUrl(), evidence.getRecordedAt());
    }

    /**
     * 编号非法与登记不存在返回同一结果：编号格式不影响调用方能否据响应判断记录是否存在。
     */
    private long parseApplicationId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw expenseNotFound();
        }
        try {
            long value = Long.parseLong(raw.trim());
            if (value < 1) {
                throw expenseNotFound();
            }
            return value;
        } catch (NumberFormatException e) {
            throw expenseNotFound();
        }
    }

    private BizException expenseNotFound() {
        return new BizException(ErrorCode.EXPENSE_NOT_FOUND, EXPENSE_NOT_FOUND_MESSAGE);
    }
}
