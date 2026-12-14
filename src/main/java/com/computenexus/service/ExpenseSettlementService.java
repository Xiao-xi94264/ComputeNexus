package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.BudgetChangeType;
import com.computenexus.domain.BudgetObject;
import com.computenexus.domain.BudgetTransaction;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.domain.Expense;
import com.computenexus.domain.ExpenseEvidence;
import com.computenexus.domain.ExpenseStatus;
import com.computenexus.domain.ProjectBudget;
import com.computenexus.domain.TeamBudget;
import com.computenexus.dto.BudgetTransactionListItem;
import com.computenexus.dto.ExpenseConfirmationRequest;
import com.computenexus.dto.ExpenseConfirmationResponse;
import com.computenexus.mapper.BudgetOccupationRepository;
import com.computenexus.mapper.BudgetTransactionRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import com.computenexus.mapper.ExpenseRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 费用确认与预算结算：负责人确认合法费用时，在同一事务内撤销该申请的占用、计入实际支出、
 * 释放差额并写入两级预算流水（ADR 0021–0022，规格第 2、5 节）。
 *
 * <p>门禁复用 {@link ExpenseAccessGuard#requireOwner}：费用登记不存在与不可见同为 404，
 * 可见但不是所属团队负责人（含申请人本人与同队成员）为 403，管理员标记本身不放行。
 *
 * <p>确认前的校验顺序（任一步失败即整体不写入，登记与申请状态、两级预算与流水保持原值）：
 * <ol>
 *   <li>费用登记必须处于待费用确认；已结算走重放分支，待修改等状态按 409 拒绝；</li>
 *   <li>费用明细合计必须等于登记的实际费用（防御性校验，正常入口不会产生不一致）；</li>
 *   <li>至少一份有效凭证：凭证链接去空白后非空；</li>
 *   <li>登记的实际费用不得超过申请当前的批准额度，超出返回 409 {@code SUPPLEMENT_REQUIRED}。</li>
 * </ol>
 *
 * <p>结算金额口径（规格第 5 节）：确认金额 = 实际费用；释放额度 = 该申请的剩余占用减确认金额。
 * 占用按剩余占用整笔撤销、已确认支出按确认金额增加，两者之差即释放额度，因此团队可用预算
 * 与项目剩余额度合计增加的量恰为释放额度。本票阶段该申请的剩余占用等于批准额度
 * （审批按批准金额占用，追加审批同样计入批准额度）。
 *
 * <p>加锁顺序沿用批准与取消：团队预算行先锁定，项目预算行随后，避免与并发审批交叉持锁。
 * 两级占用都不低于剩余占用时才写入任何变更；状态流转用条件更新（费用登记待费用确认、
 * 申请待费用确认），影响 0 行时整个事务回滚，不重复结算。
 *
 * <p>同一操作编号重放返回原确认金额、释放额度与流水关联，不重新写入；换一个操作编号确认
 * 已结算的登记按 409 {@code INVALID_TRANSITION} 拒绝，操作编号被另一次结算占用时同样按冲突拒绝
 * （唯一约束兜底）。重放的专项验收在 06 票。
 */
@Service
public class ExpenseSettlementService {

    private static final String EXPENSE_NOT_FOUND_MESSAGE = "费用登记不存在";

    private static final String OPERATION_NUMBER_REQUIRED_MESSAGE = "操作编号不能为空";

    private static final String OPERATION_NUMBER_TOO_LONG_MESSAGE = "操作编号过长";

    private static final String TRANSITION_NOT_ALLOWED_MESSAGE = "费用登记当前状态不允许确认";

    private static final String SETTLED_MESSAGE = "费用登记已结算，不能用新的操作编号重复确认";

    private static final String ITEM_TOTAL_MISMATCH_MESSAGE = "费用明细合计与登记的实际费用不一致";

    private static final String EVIDENCE_REQUIRED_MESSAGE = "确认前至少需要一份有效凭证";

    private static final String SUPPLEMENT_REQUIRED_MESSAGE = "实际费用超出批准额度，需要先完成追加预算审批";

    private static final String APPLICATION_MISSING_MESSAGE = "费用登记对应的算力申请不存在";

    private static final String APPROVED_AMOUNT_MISSING_MESSAGE = "申请缺少批准额度，无法结算";

    private static final String OPERATION_NUMBER_CONFLICT_MESSAGE = "操作编号已被另一次结算使用";

    private static final String TEAM_BUDGET_MISSING_MESSAGE = "团队预算记录缺失，无法结算";

    private static final String PROJECT_BUDGET_MISSING_MESSAGE = "项目预算记录缺失，无法结算";

    private static final String OCCUPATION_INCONSISTENT_MESSAGE = "预算占用低于申请的批准额度，无法结算";

    private static final String SETTLEMENT_WRITE_FAILED_MESSAGE = "预算结算写入失败";

    private static final String APPLICATION_TRANSITION_MESSAGE = "算力申请当前状态不允许结算";

    /** 与 {@code expense.operation_no} 的列宽一致。 */
    private static final int OPERATION_NUMBER_MAX_LENGTH = 64;

    private final ExpenseAccessGuard expenseAccessGuard;

    private final ExpenseRepository expenseRepository;

    private final ComputeApplicationRepository computeApplicationRepository;

    private final BudgetOccupationRepository budgetOccupationRepository;

    private final BudgetTransactionRepository budgetTransactionRepository;

    private final ClockProvider clockProvider;

    public ExpenseSettlementService(ExpenseAccessGuard expenseAccessGuard,
                                    ExpenseRepository expenseRepository,
                                    ComputeApplicationRepository computeApplicationRepository,
                                    BudgetOccupationRepository budgetOccupationRepository,
                                    BudgetTransactionRepository budgetTransactionRepository,
                                    ClockProvider clockProvider) {
        this.expenseAccessGuard = expenseAccessGuard;
        this.expenseRepository = expenseRepository;
        this.computeApplicationRepository = computeApplicationRepository;
        this.budgetOccupationRepository = budgetOccupationRepository;
        this.budgetTransactionRepository = budgetTransactionRepository;
        this.clockProvider = clockProvider;
    }

    /**
     * 确认一笔费用登记并结算两级预算。
     *
     * @param expenseIdRaw 路径中的费用登记编号；非法与不存在同按 404 处理
     * @param request      本次结算的操作编号
     * @param accountId    当前登录账号编号，作为确认人；不能由请求指定
     * @throws BizException 操作编号缺失或过长返回 {@link ErrorCode#INVALID_INPUT}；
     *                      费用登记不存在或超出查看范围返回 {@link ErrorCode#EXPENSE_NOT_FOUND}；
     *                      可见但不是所属团队负责人返回 {@link ErrorCode#EXPENSE_FORBIDDEN}；
     *                      登记不处于待费用确认、明细合计与实际费用不一致或已用别的操作编号结算
     *                      返回 {@link ErrorCode#EXPENSE_INVALID_TRANSITION}；
     *                      没有有效凭证返回 {@link ErrorCode#INVALID_EVIDENCE}；
     *                      实际费用超出批准额度返回 {@link ErrorCode#SUPPLEMENT_REQUIRED}
     */
    @Transactional
    public ExpenseConfirmationResponse confirm(String expenseIdRaw, ExpenseConfirmationRequest request,
                                               long accountId) {
        long expenseId = parseExpenseId(expenseIdRaw);
        // 入参先校验：操作编号缺失或超长不读取任何登记、不触碰预算。
        String operationNumber = requireOperationNumber(request);

        Expense expense = expenseAccessGuard.requireOwner(expenseId, accountId);
        if (expense.getStatus() == ExpenseStatus.SETTLED) {
            return replayOf(expense, operationNumber);
        }
        if (expense.getStatus() != ExpenseStatus.PENDING_EXPENSE_CONFIRMATION) {
            // 规格第 2 节：失败时返回具体原因及当前状态。
            throw invalidTransition(TRANSITION_NOT_ALLOWED_MESSAGE + "：" + expense.getStatus().name());
        }

        requireItemTotalMatchesRecordedAmount(expense);
        requireValidEvidence(expense);

        // 与追加审批共用团队预算锁，等在先的审批提交后再读取已含追加的批准总额。
        TeamBudget teamBudget = budgetOccupationRepository.lockTeamBudget(expense.getTeamId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, TEAM_BUDGET_MISSING_MESSAGE));
        ComputeApplication application = computeApplicationRepository.findById(expense.getApplicationId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, APPLICATION_MISSING_MESSAGE));
        // 等待团队预算锁期间，另一笔确认请求可能已经完成了同一登记的结算。
        if (application.getStatus() == ComputeApplicationStatus.SETTLED) {
            Expense settledExpense = reload(expenseId);
            if (settledExpense.getStatus() == ExpenseStatus.SETTLED) {
                return replayOf(settledExpense, operationNumber);
            }
        }
        if (application.getStatus() != ComputeApplicationStatus.PENDING_EXPENSE_CONFIRMATION) {
            throw invalidTransition(APPLICATION_TRANSITION_MESSAGE + "：" + application.getStatus().name());
        }

        BigDecimal confirmedAmount = expense.getActualAmount();
        // 剩余占用：该申请仍占用的额度。审批按批准金额占用，追加审批同样计入批准额度，
        // 因此本票阶段剩余占用即批准额度；引入部分释放后再改为按申请累计占用。
        BigDecimal remainingOccupation = requireRemainingOccupation(application);
        BigDecimal releasedAmount = remainingOccupation.subtract(confirmedAmount);
        if (releasedAmount.signum() < 0) {
            throw new BizException(ErrorCode.SUPPLEMENT_REQUIRED,
                    SUPPLEMENT_REQUIRED_MESSAGE + "，费用登记当前状态为 " + expense.getStatus().name());
        }

        if (teamBudget.getOccupiedBudget().compareTo(remainingOccupation) < 0) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, OCCUPATION_INCONSISTENT_MESSAGE);
        }
        // 团队锁定后再锁定并校验项目占用：固定「团队先于项目」的加锁顺序。
        ProjectBudget projectBudget = budgetOccupationRepository
                .lockProjectBudget(expense.getTeamId(), application.getProjectId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, PROJECT_BUDGET_MISSING_MESSAGE));
        if (projectBudget.getOccupiedBudget().compareTo(remainingOccupation) < 0) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, OCCUPATION_INCONSISTENT_MESSAGE);
        }

        BigDecimal teamOccupiedBefore = teamBudget.getOccupiedBudget();
        BigDecimal projectOccupiedBefore = projectBudget.getOccupiedBudget();
        Instant now = clockProvider.now();

        try {
            // 状态谓词拦住并发结算：另一请求已结算时收敛到重放或状态冲突，整个事务不写预算。
            if (expenseRepository.settleIfPendingConfirmation(expense.getId(), accountId, operationNumber,
                    releasedAmount, now) == 0) {
                return replayOf(reload(expense.getId()), operationNumber);
            }
            if (computeApplicationRepository.updateStatusIfCurrent(application.getId(),
                    ComputeApplicationStatus.PENDING_EXPENSE_CONFIRMATION,
                    ComputeApplicationStatus.SETTLED) == 0) {
                throw invalidTransition(APPLICATION_TRANSITION_MESSAGE);
            }

            // 占用按剩余占用整笔撤销，已确认支出按确认金额增加：两者之差即释放额度。
            if (budgetOccupationRepository.decreaseTeamOccupied(teamBudget.getId(), remainingOccupation) == 0
                    || budgetOccupationRepository.decreaseProjectOccupied(projectBudget.getId(),
                    remainingOccupation) == 0
                    || budgetOccupationRepository.increaseTeamConfirmedExpense(teamBudget.getId(),
                    confirmedAmount) == 0
                    || budgetOccupationRepository.increaseProjectConfirmedExpense(projectBudget.getId(),
                    confirmedAmount) == 0) {
                throw new BizException(ErrorCode.INTERNAL_ERROR, SETTLEMENT_WRITE_FAILED_MESSAGE);
            }

            // 同一次结算的两级流水共用操作编号，预算对象分别为团队与项目；金额对记该对象的占用。
            budgetTransactionRepository.insert(new BudgetTransaction(operationNumber, expense.getTeamId(),
                    application.getProjectId(), application.getId(), expense.getId(), BudgetObject.TEAM,
                    BudgetChangeType.SETTLE, teamOccupiedBefore,
                    teamOccupiedBefore.subtract(remainingOccupation), now));
            budgetTransactionRepository.insert(new BudgetTransaction(operationNumber, expense.getTeamId(),
                    application.getProjectId(), application.getId(), expense.getId(), BudgetObject.PROJECT,
                    BudgetChangeType.SETTLE, projectOccupiedBefore,
                    projectOccupiedBefore.subtract(remainingOccupation), now));
        } catch (DuplicateKeyException e) {
            // 操作编号已被另一次结算使用：唯一约束兜底并发撞号，按业务冲突返回而不是 500。
            throw invalidTransition(OPERATION_NUMBER_CONFLICT_MESSAGE);
        }

        return new ExpenseConfirmationResponse(expense.getId(), application.getId(), ExpenseStatus.SETTLED,
                confirmedAmount, releasedAmount, operationNumber, transactionsOf(operationNumber));
    }

    /**
     * 按原操作编号重放已结算的结果：确认金额、释放额度与流水关联都取结算时落库的值。
     *
     * <p>换一个操作编号不是重放而是重复结算，按 409 {@code INVALID_TRANSITION} 拒绝；
     * 任一分支都不写入，预算与流水保持原值（ADR 0022「重复确认只结算一次」）。
     */
    private ExpenseConfirmationResponse replayOf(Expense expense, String operationNumber) {
        if (!operationNumber.equals(expense.getOperationNumber())) {
            throw invalidTransition(SETTLED_MESSAGE);
        }
        return new ExpenseConfirmationResponse(expense.getId(), expense.getApplicationId(), expense.getStatus(),
                expense.getActualAmount(), expense.getReleasedAmount(), operationNumber,
                transactionsOf(operationNumber));
    }

    /**
     * 读取某次结算写入的两级流水：团队行在前、项目行在后。
     */
    private List<BudgetTransactionListItem> transactionsOf(String operationNumber) {
        return budgetTransactionRepository.findByOperationNumber(operationNumber).stream()
                .map(BudgetTransactionListItem::of)
                .toList();
    }

    /**
     * 明细合计必须等于登记的实际费用：登记入口按合计写入，不等说明库内记录已被改写，
     * 此时按原样确认会结出与明细不符的支出，因此拒绝并保持预算原值。
     */
    private void requireItemTotalMatchesRecordedAmount(Expense expense) {
        BigDecimal itemTotal = expenseRepository.findItemsByExpenseId(expense.getId()).stream()
                .map(item -> item.getAmount() == null ? BigDecimal.ZERO : item.getAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (itemTotal.compareTo(expense.getActualAmount()) != 0) {
            throw invalidTransition(ITEM_TOTAL_MISMATCH_MESSAGE);
        }
    }

    /**
     * 至少一份有效凭证：存在一条凭证记录且链接去空白后非空（规格第 5 节、规格复核清单）。
     */
    private void requireValidEvidence(Expense expense) {
        boolean hasEvidence = expenseRepository.findEvidencesByExpenseId(expense.getId()).stream()
                .map(ExpenseEvidence::getEvidenceUrl)
                .anyMatch(url -> url != null && !url.isBlank());
        if (!hasEvidence) {
            throw new BizException(ErrorCode.INVALID_EVIDENCE, EVIDENCE_REQUIRED_MESSAGE);
        }
    }

    private BigDecimal requireRemainingOccupation(ComputeApplication application) {
        BigDecimal approvedAmount = application.getApprovedAmount();
        if (approvedAmount == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, APPROVED_AMOUNT_MISSING_MESSAGE);
        }
        return approvedAmount;
    }

    private Expense reload(long expenseId) {
        return expenseRepository.findById(expenseId).orElseThrow(this::expenseNotFound);
    }

    private String requireOperationNumber(ExpenseConfirmationRequest request) {
        String value = request == null || request.getOperationNumber() == null
                ? null : request.getOperationNumber().trim();
        if (value == null || value.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_INPUT, OPERATION_NUMBER_REQUIRED_MESSAGE);
        }
        if (value.length() > OPERATION_NUMBER_MAX_LENGTH) {
            throw new BizException(ErrorCode.INVALID_INPUT, OPERATION_NUMBER_TOO_LONG_MESSAGE);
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
