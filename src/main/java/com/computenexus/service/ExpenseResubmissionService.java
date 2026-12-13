package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.ExpenseAmountRules;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.domain.Expense;
import com.computenexus.domain.ExpenseEvidence;
import com.computenexus.domain.ExpenseItem;
import com.computenexus.domain.ExpenseStatus;
import com.computenexus.dto.ExpenseDetail;
import com.computenexus.dto.ExpenseSubmissionRequest;
import com.computenexus.mapper.ComputeApplicationRepository;
import com.computenexus.mapper.ExpenseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 费用重提：待修改的费用登记由原登记人修正后，用原登记编号重新进入待费用确认
 * （ADR 0021、0023，规格第 2、4 节）。
 *
 * <p>重提人按规格第 2 节「原申请人或接手的负责人」，复用 {@link ExpenseRegistrarGuard}
 * 与提交入口同一口径：申请人本人（仍是有效成员）或接手该申请的所属团队负责人。
 * 可见性沿用算力申请的归属判定（见 {@link ApplicationViewScope}）：其他成员与跨团队身份
 * 按不可见处理（404 {@code EXPENSE_NOT_FOUND}），可见但非登记人按无操作权限拒绝
 * （403 {@code EXPENSE_FORBIDDEN}）。
 *
 * <p>只有待修改的登记能被重提：仍待费用确认、已结算都按 409 {@code INVALID_TRANSITION} 拒绝。
 * 费用明细与凭证复用 02 票的 {@link ExpenseRequestParser} 与 {@link ExpenseAmountRules}：
 * 金额问题 422 {@code INVALID_AMOUNT}，结构性输入问题 400 {@code INVALID_INPUT}。
 *
 * <p>事务边界：登记状态、登记人、实际费用与明细、凭证的整体替换在同一事务内写入；
 * 任一步失败全部回滚，不存在半条记录。登记编号不变，退回原因不在更新列内——
 * 重提保留退回记录（规格第 2 节）。算力申请保持待费用确认，两级预算占用、
 * 已确认支出与预算流水保持原值；只有登记处于待费用确认时才能确认结算（04 票），
 * 因此重提不触碰任何预算数据。
 */
@Service
public class ExpenseResubmissionService {

    private static final String EXPENSE_NOT_FOUND_MESSAGE = "费用登记不存在";

    private static final String REGISTRAR_REQUIRED_MESSAGE = "只有申请人或接手该申请的团队负责人可以重提费用";

    private static final String TRANSITION_NOT_ALLOWED_MESSAGE = "费用登记当前状态不允许重提";

    private static final String APPLICATION_TRANSITION_MESSAGE = "算力申请当前状态不允许重提费用";

    private static final String APPLICATION_MISSING_MESSAGE = "费用登记对应的算力申请不存在";

    private static final String TOTAL_AMOUNT_LABEL = "实际费用合计";

    private static final String EXPENSE_WRITE_FAILED_MESSAGE = "费用登记写入后读取失败";

    private final ExpenseAccessGuard expenseAccessGuard;

    private final ExpenseRegistrarGuard expenseRegistrarGuard;

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ExpenseRequestParser expenseRequestParser;

    private final ExpenseRepository expenseRepository;

    private final ExpenseQueryService expenseQueryService;

    private final ClockProvider clockProvider;

    public ExpenseResubmissionService(ExpenseAccessGuard expenseAccessGuard,
                                      ExpenseRegistrarGuard expenseRegistrarGuard,
                                      ComputeApplicationRepository computeApplicationRepository,
                                      ExpenseRequestParser expenseRequestParser,
                                      ExpenseRepository expenseRepository,
                                      ExpenseQueryService expenseQueryService,
                                      ClockProvider clockProvider) {
        this.expenseAccessGuard = expenseAccessGuard;
        this.expenseRegistrarGuard = expenseRegistrarGuard;
        this.computeApplicationRepository = computeApplicationRepository;
        this.expenseRequestParser = expenseRequestParser;
        this.expenseRepository = expenseRepository;
        this.expenseQueryService = expenseQueryService;
        this.clockProvider = clockProvider;
    }

    /**
     * 重提一笔待修改的费用登记，返回原编号下重提后的登记详情（待费用确认状态与保留的退回原因）。
     *
     * @param expenseIdRaw 路径中的费用登记编号；非法与不存在同按 404 处理
     * @param request      更新后的费用明细与凭证
     * @param accountId    当前登录账号编号，作为重提人；不能由请求指定
     * @throws BizException 费用登记不存在或超出查看范围返回 {@link ErrorCode#EXPENSE_NOT_FOUND}；
     *                      可见但调用者既非申请人也非接手负责人返回 {@link ErrorCode#EXPENSE_FORBIDDEN}；
     *                      登记不处于待修改或申请不处于待费用确认返回
     *                      {@link ErrorCode#EXPENSE_INVALID_TRANSITION}；
     *                      金额非法返回 {@link ErrorCode#INVALID_AMOUNT}；
     *                      明细或凭证链接不合法返回 {@link ErrorCode#INVALID_INPUT}
     */
    @Transactional
    public ExpenseDetail resubmit(String expenseIdRaw, ExpenseSubmissionRequest request, long accountId) {
        long expenseId = parseExpenseId(expenseIdRaw);
        Expense expense = expenseAccessGuard.requireVisible(expenseId, accountId);
        if (expense.getStatus() != ExpenseStatus.PENDING_REVISION) {
            // 规格第 2 节：失败时返回具体原因及当前状态。
            throw invalidTransition(TRANSITION_NOT_ALLOWED_MESSAGE + "：" + expense.getStatus().name());
        }

        ComputeApplication application = computeApplicationRepository.findById(expense.getApplicationId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, APPLICATION_MISSING_MESSAGE));
        if (application.getStatus() != ComputeApplicationStatus.PENDING_EXPENSE_CONFIRMATION) {
            throw invalidTransition(APPLICATION_TRANSITION_MESSAGE);
        }
        if (!expenseRegistrarGuard.isRegistrar(application, accountId)) {
            throw new BizException(ErrorCode.EXPENSE_FORBIDDEN, REGISTRAR_REQUIRED_MESSAGE);
        }

        // 状态先于金额解析（沿用 02 票口径），解析失败不触碰任何数据。
        List<ExpenseItemInput> items = expenseRequestParser.parseItems(request);
        List<String> evidenceUrls = expenseRequestParser.parseEvidenceUrls(request);
        BigDecimal actualAmount = ExpenseAmountRules.requireRepresentable(
                items.stream().map(ExpenseItemInput::amount).reduce(BigDecimal.ZERO, BigDecimal::add),
                TOTAL_AMOUNT_LABEL);

        // 状态谓词拦住并发确认或重提：另一请求已改变状态时整个事务不写入。
        if (expenseRepository.resubmitIfPendingRevision(expense.getId(), accountId, actualAmount) == 0) {
            throw invalidTransition(TRANSITION_NOT_ALLOWED_MESSAGE);
        }

        // 明细与凭证整体替换：删除后按提交顺序重写，登记编号与退回原因不变。
        expenseRepository.deleteItemsByExpenseId(expense.getId());
        expenseRepository.deleteEvidencesByExpenseId(expense.getId());
        Instant now = clockProvider.now();
        for (ExpenseItemInput itemInput : items) {
            ExpenseItem item = new ExpenseItem();
            item.setExpenseId(expense.getId());
            item.setName(itemInput.name());
            item.setAmount(itemInput.amount());
            expenseRepository.insertItem(item);
        }
        for (String evidenceUrl : evidenceUrls) {
            ExpenseEvidence evidence = new ExpenseEvidence();
            evidence.setExpenseId(expense.getId());
            evidence.setEvidenceUrl(evidenceUrl);
            evidence.setRecordedAt(now);
            expenseRepository.insertEvidence(evidence);
        }

        Expense resubmitted = expenseRepository.findById(expense.getId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, EXPENSE_WRITE_FAILED_MESSAGE));
        return expenseQueryService.detailOf(resubmitted);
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
