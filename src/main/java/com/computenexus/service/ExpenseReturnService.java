package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Expense;
import com.computenexus.domain.ExpenseStatus;
import com.computenexus.dto.ExpenseDetail;
import com.computenexus.dto.ExpenseReturnRequest;
import com.computenexus.mapper.ExpenseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 费用退回：所属团队负责人对凭证或金额有误的待费用确认登记退回，登记转为待修改并保留原因
 * （ADR 0021–0023，规格第 2、4 节）。
 *
 * <p>门禁复用 {@link ExpenseAccessGuard#requireOwner}：费用登记不存在与不可见同为 404，
 * 可见但不是所属团队负责人（含申请人本人与同队成员）为 403，管理员标记本身不放行。
 *
 * <p>退回必须带原因：缺失、空白或超过列宽按 422 {@code INVALID_INPUT} 拒绝（规格第 4 节
 * 对退回接口声明 422 INVALID_INPUT）。只有待费用确认的登记能被退回；已结算与待修改
 * 按 409 {@code INVALID_TRANSITION} 拒绝，失败时返回具体原因及当前状态。
 *
 * <p>退回只改费用登记：状态由条件更新从待费用确认流转为待修改，算力申请仍待费用确认，
 * 两级预算占用、已确认支出与预算流水保持原值，费用明细与凭证不动——修正发生在随后的重提。
 */
@Service
public class ExpenseReturnService {

    private static final String EXPENSE_NOT_FOUND_MESSAGE = "费用登记不存在";

    private static final String RETURN_REASON_REQUIRED_MESSAGE = "退回原因不能为空";

    private static final String RETURN_REASON_TOO_LONG_MESSAGE = "退回原因过长";

    private static final String TRANSITION_NOT_ALLOWED_MESSAGE = "费用登记当前状态不允许退回";

    /** 与 {@code expense.return_reason} 的列宽一致。 */
    private static final int RETURN_REASON_MAX_LENGTH = 512;

    private final ExpenseAccessGuard expenseAccessGuard;

    private final ExpenseRepository expenseRepository;

    private final ExpenseQueryService expenseQueryService;

    public ExpenseReturnService(ExpenseAccessGuard expenseAccessGuard,
                                ExpenseRepository expenseRepository,
                                ExpenseQueryService expenseQueryService) {
        this.expenseAccessGuard = expenseAccessGuard;
        this.expenseRepository = expenseRepository;
        this.expenseQueryService = expenseQueryService;
    }

    /**
     * 退回一笔待费用确认的费用登记，返回退回后的登记详情（待修改状态与退回原因）。
     *
     * @param expenseIdRaw 路径中的费用登记编号；非法与不存在同按 404 处理
     * @param request      退回原因
     * @param accountId    当前登录账号编号，作为退回人；不能由请求指定
     * @throws BizException 退回原因缺失、空白或过长返回 {@link ErrorCode#EXPENSE_INVALID_INPUT}；
     *                      费用登记不存在或超出查看范围返回 {@link ErrorCode#EXPENSE_NOT_FOUND}；
     *                      可见但不是所属团队负责人返回 {@link ErrorCode#EXPENSE_FORBIDDEN}；
     *                      登记不处于待费用确认返回 {@link ErrorCode#EXPENSE_INVALID_TRANSITION}
     */
    @Transactional
    public ExpenseDetail returnExpense(String expenseIdRaw, ExpenseReturnRequest request, long accountId) {
        long expenseId = parseExpenseId(expenseIdRaw);
        // 入参先校验：原因缺失或超长不读取任何登记，与确认入口先校验操作编号的顺序一致。
        String reason = requireReturnReason(request);

        Expense expense = expenseAccessGuard.requireOwner(expenseId, accountId);
        if (expense.getStatus() != ExpenseStatus.PENDING_EXPENSE_CONFIRMATION) {
            // 规格第 2 节：失败时返回具体原因及当前状态。
            throw invalidTransition(TRANSITION_NOT_ALLOWED_MESSAGE + "：" + expense.getStatus().name());
        }

        // 状态谓词拦住并发确认或退回：另一请求已改变状态时整个事务不写入。
        if (expenseRepository.returnIfPendingConfirmation(expense.getId(), reason) == 0) {
            throw invalidTransition(TRANSITION_NOT_ALLOWED_MESSAGE);
        }

        return expenseQueryService.detailOf(reload(expense.getId()));
    }

    private Expense reload(long expenseId) {
        return expenseRepository.findById(expenseId).orElseThrow(this::expenseNotFound);
    }

    private String requireReturnReason(ExpenseReturnRequest request) {
        String value = request == null || request.getReason() == null ? null : request.getReason().trim();
        if (value == null || value.isEmpty()) {
            throw new BizException(ErrorCode.EXPENSE_INVALID_INPUT, RETURN_REASON_REQUIRED_MESSAGE);
        }
        if (value.length() > RETURN_REASON_MAX_LENGTH) {
            throw new BizException(ErrorCode.EXPENSE_INVALID_INPUT, RETURN_REASON_TOO_LONG_MESSAGE);
        }
        return value;
    }

    /**
     * 编号非法与登记不存在返回同一结果：编号格式不影响调用方能否据响应判断记录是否存在。
     */
    private long parseExpenseId(String raw) {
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

    private BizException invalidTransition(String message) {
        return new BizException(ErrorCode.EXPENSE_INVALID_TRANSITION, message);
    }
}
