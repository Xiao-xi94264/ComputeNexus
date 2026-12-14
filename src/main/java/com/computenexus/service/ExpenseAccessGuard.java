package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Expense;
import com.computenexus.mapper.ExpenseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 费用登记的负责人校验，供随后的费用确认、退回与更正入口复用。
 *
 * <p>判定顺序与查询入口一致：先按查看范围判定可见性，费用登记不存在与不可见返回同一结果；
 * 可见后再要求调用者是所属团队负责人，因此申请人本人与同队普通成员得到拒绝。
 * 管理员标记本身不放行；管理员若恰好是所属团队负责人，则按负责人身份通过。
 *
 * <p>查看范围沿用算力申请的口径（见 {@link ApplicationViewScope}）：负责人按所属团队，
 * 普通成员只认本人申请下的登记。本票只提供校验，不改变任何数据。
 */
@Service
public class ExpenseAccessGuard {

    private static final String EXPENSE_NOT_FOUND_MESSAGE = "费用登记不存在";

    private static final String TEAM_OWNER_REQUIRED_MESSAGE = "需要所属团队的负责人权限";

    private final ExpenseRepository expenseRepository;

    private final ApplicationViewScope applicationViewScope;

    private final PermissionService permissionService;

    public ExpenseAccessGuard(ExpenseRepository expenseRepository,
                              ApplicationViewScope applicationViewScope,
                              PermissionService permissionService) {
        this.expenseRepository = expenseRepository;
        this.applicationViewScope = applicationViewScope;
        this.permissionService = permissionService;
    }

    /**
     * 校验调用者是否有权处理指定费用登记。
     *
     * @param expenseId 费用登记编号
     * @param accountId 当前登录账号编号，只来自会话
     * @return 通过校验的费用登记，供确认入口在同一流程内继续使用
     * @throws BizException 费用登记不存在或超出查看范围返回 {@link ErrorCode#EXPENSE_NOT_FOUND}；
     *                      可见但调用者不是所属团队负责人返回 {@link ErrorCode#EXPENSE_FORBIDDEN}
     */
    @Transactional(readOnly = true)
    public Expense requireOwner(long expenseId, long accountId) {
        Expense expense = requireVisible(expenseId, accountId);
        if (!permissionService.isTeamOwner(expense.getTeamId(), accountId)) {
            throw new BizException(ErrorCode.EXPENSE_FORBIDDEN, TEAM_OWNER_REQUIRED_MESSAGE);
        }
        return expense;
    }

    /**
     * 只判定查看范围，不做负责人校验，供退回后重提入口使用：重提要求的是登记人
     * （申请人本人或接手的负责人，见 {@link ExpenseRegistrarGuard}），而不是所属团队负责人。
     *
     * @param expenseId 费用登记编号
     * @param accountId 当前登录账号编号，只来自会话
     * @return 可见的费用登记，供重提入口在同一流程内继续校验登记人与状态
     * @throws BizException 费用登记不存在或超出查看范围返回 {@link ErrorCode#EXPENSE_NOT_FOUND}
     */
    @Transactional(readOnly = true)
    public Expense requireVisible(long expenseId, long accountId) {
        Expense expense = expenseRepository.findById(expenseId)
                .orElseThrow(ExpenseAccessGuard::expenseNotFound);
        if (!applicationViewScope.canView(expense.getTeamId(), expense.getApplicantAccountId(), accountId)) {
            throw expenseNotFound();
        }
        return expense;
    }

    /** 非法编号与不可见登记使用同一个错误。 */
    static long parseExpenseId(String raw) {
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

    static BizException expenseNotFound() {
        return new BizException(ErrorCode.EXPENSE_NOT_FOUND, EXPENSE_NOT_FOUND_MESSAGE);
    }
}
