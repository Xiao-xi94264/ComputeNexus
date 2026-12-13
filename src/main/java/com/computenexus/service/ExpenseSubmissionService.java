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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 费用登记提交：在已批准申请下保存一份登记、若干费用明细与凭证，并让申请进入待费用确认。
 *
 * <p>校验顺序（任一步失败即整体不写入）：申请编号合法；申请可见；调用者是该笔申请的登记人；
 * 该申请尚无费用登记；申请处于已批准；费用明细与凭证链接合法。
 *
 * <p>登记人按规格第 1、2 节：申请人本人（仍是有效成员），或接手了该申请的所属团队负责人。
 * 接手以申请的经办人为准，经办人只在成员关系失效时被改写为负责人（ADR 0004），
 * 因此仍在职成员的申请由其本人登记。可见性沿用算力申请的归属判定（见 {@link ApplicationViewScope}）：
 * 其他成员与跨团队身份按不可见处理（404 {@code APPLICATION_NOT_FOUND}），
 * 所属团队负责人可见但未接手时按无操作权限拒绝（403 {@code EXPENSE_FORBIDDEN}）。
 *
 * <p>重复登记先于状态校验：一笔申请至多一份登记（规格第 3 节「算力申请唯一」），
 * 第二次提交返回 409 {@code EXPENSE_EXISTS}，而不是因申请已转为待费用确认返回状态冲突。
 * 并发窗口内若另一笔提交先流转了申请状态，按同一口径复核是否已有登记：有则
 * {@code EXPENSE_EXISTS}，无则 {@code EXPENSE_INVALID_TRANSITION}；写入仍由
 * {@code uk_expense_application} 唯一约束兜底。
 *
 * <p>金额口径：币种沿用算力申请，不由请求指定；实际费用为全部明细之和，逐项与合计都按
 * {@link ExpenseAmountRules} 校验（大于 0、两位小数、列宽可表示）。
 *
 * <p>事务边界：登记、明细、凭证与申请状态在同一事务内写入，申请由已批准流转为待费用确认。
 * 本票不写预算流水、不改两级占用：费用确认、追加审批与结算由后续票处理（ADR 0021–0022）。
 */
@Service
public class ExpenseSubmissionService {

    private static final String EXPENSE_EXISTS_MESSAGE = "该算力申请已有费用登记";

    private static final String TRANSITION_NOT_ALLOWED_MESSAGE = "算力申请当前状态不允许登记费用";

    private static final String REGISTRAR_REQUIRED_MESSAGE = "只有申请人或接手该申请的团队负责人可以登记费用";

    private static final String TOTAL_AMOUNT_LABEL = "实际费用合计";

    private static final String EXPENSE_WRITE_FAILED_MESSAGE = "费用登记写入后读取失败";

    private final ApplicationRequestParser applicationRequestParser;

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationViewScope applicationViewScope;

    private final PermissionService permissionService;

    private final ExpenseRequestParser expenseRequestParser;

    private final ExpenseRepository expenseRepository;

    private final ExpenseQueryService expenseQueryService;

    private final ClockProvider clockProvider;

    public ExpenseSubmissionService(ApplicationRequestParser applicationRequestParser,
                                    ComputeApplicationRepository computeApplicationRepository,
                                    ApplicationViewScope applicationViewScope,
                                    PermissionService permissionService,
                                    ExpenseRequestParser expenseRequestParser,
                                    ExpenseRepository expenseRepository,
                                    ExpenseQueryService expenseQueryService,
                                    ClockProvider clockProvider) {
        this.applicationRequestParser = applicationRequestParser;
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationViewScope = applicationViewScope;
        this.permissionService = permissionService;
        this.expenseRequestParser = expenseRequestParser;
        this.expenseRepository = expenseRepository;
        this.expenseQueryService = expenseQueryService;
        this.clockProvider = clockProvider;
    }

    /**
     * 登记一笔实际费用，返回与读取接口同源的费用登记详情。
     *
     * @param applicationIdRaw 路径中的算力申请编号；非法与不可见同按 404 处理
     * @param request          费用明细与凭证
     * @param accountId        当前登录账号编号，作为登记人；不能由请求指定
     * @throws BizException 申请不存在或超出查看范围返回 {@link ErrorCode#APPLICATION_NOT_FOUND}；
     *                      可见但调用者既非申请人也非接手负责人返回 {@link ErrorCode#EXPENSE_FORBIDDEN}；
     *                      该申请已有登记返回 {@link ErrorCode#EXPENSE_EXISTS}；
     *                      申请不是已批准返回 {@link ErrorCode#EXPENSE_INVALID_TRANSITION}；
     *                      金额非法返回 {@link ErrorCode#INVALID_AMOUNT}；
     *                      明细或凭证链接不合法返回 {@link ErrorCode#INVALID_INPUT}
     */
    @Transactional
    public ExpenseDetail submit(String applicationIdRaw, ExpenseSubmissionRequest request, long accountId) {
        long applicationId = applicationRequestParser.applicationId(applicationIdRaw);
        ComputeApplication application = computeApplicationRepository.findById(applicationId)
                .orElseThrow(applicationRequestParser::applicationNotFound);

        // 门禁先于读取入参以外的状态：不可见的申请不透露是否已有登记，可见但非登记人直接拒绝。
        if (!applicationViewScope.canView(application, accountId)) {
            throw applicationRequestParser.applicationNotFound();
        }
        if (!isRegistrar(application, accountId)) {
            throw new BizException(ErrorCode.EXPENSE_FORBIDDEN, REGISTRAR_REQUIRED_MESSAGE);
        }
        if (expenseRepository.existsByApplicationId(applicationId)) {
            throw expenseExists();
        }
        if (application.getStatus() != ComputeApplicationStatus.APPROVED) {
            throw transitionNotAllowed();
        }

        List<ExpenseItemInput> items = expenseRequestParser.parseItems(request);
        List<String> evidenceUrls = expenseRequestParser.parseEvidenceUrls(request);

        // 状态谓词先于写入：并发下另一笔提交已流转状态时不重复登记。
        if (computeApplicationRepository.updateStatusIfCurrent(applicationId,
                ComputeApplicationStatus.APPROVED,
                ComputeApplicationStatus.PENDING_EXPENSE_CONFIRMATION) == 0) {
            throw expenseRepository.existsByApplicationId(applicationId)
                    ? expenseExists()
                    : transitionNotAllowed();
        }

        BigDecimal actualAmount = ExpenseAmountRules.requireRepresentable(
                items.stream().map(ExpenseItemInput::amount).reduce(BigDecimal.ZERO, BigDecimal::add),
                TOTAL_AMOUNT_LABEL);

        Instant now = clockProvider.now();
        Expense expense = new Expense();
        expense.setApplicationId(applicationId);
        expense.setRegistrarAccountId(accountId);
        // 币种沿用算力申请，与所属团队预算同币种，不改写为请求值。
        expense.setCurrency(application.getCurrency());
        expense.setActualAmount(actualAmount);
        expense.setStatus(ExpenseStatus.PENDING_EXPENSE_CONFIRMATION);
        expense.setRecordedAt(now);

        long expenseId;
        try {
            expenseId = expenseRepository.insert(expense);
        } catch (DuplicateKeyException e) {
            // 并发下另一笔登记先写入：唯一约束兜底，整体回滚后按重复登记拒绝。
            throw expenseExists();
        }
        for (ExpenseItemInput itemInput : items) {
            ExpenseItem item = new ExpenseItem();
            item.setExpenseId(expenseId);
            item.setName(itemInput.name());
            item.setAmount(itemInput.amount());
            expenseRepository.insertItem(item);
        }
        for (String evidenceUrl : evidenceUrls) {
            ExpenseEvidence evidence = new ExpenseEvidence();
            evidence.setExpenseId(expenseId);
            evidence.setEvidenceUrl(evidenceUrl);
            evidence.setRecordedAt(now);
            expenseRepository.insertEvidence(evidence);
        }

        Expense saved = expenseRepository.findById(expenseId)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, EXPENSE_WRITE_FAILED_MESSAGE));
        return expenseQueryService.detailOf(saved);
    }

    /**
     * 调用者是否是这笔申请的登记人：申请人本人且成员关系仍有效，或接手该申请的所属团队负责人。
     *
     * <p>经办人只在成员关系失效时被改写为负责人（ADR 0004），因此「经办人是负责人」即已接手；
     * 仍在职成员的申请经办人是成员本人，负责人不能代为登记（规格第 1、2 节）。
     */
    private boolean isRegistrar(ComputeApplication application, long accountId) {
        Long teamId = application.getTeamId();
        if (application.getApplicantAccountId() != null
                && application.getApplicantAccountId() == accountId
                && permissionService.isActiveMember(teamId, accountId)) {
            return true;
        }
        return application.getHandlerAccountId() != null
                && application.getHandlerAccountId() == accountId
                && permissionService.isTeamOwner(teamId, accountId);
    }

    private BizException expenseExists() {
        return new BizException(ErrorCode.EXPENSE_EXISTS, EXPENSE_EXISTS_MESSAGE);
    }

    private BizException transitionNotAllowed() {
        return new BizException(ErrorCode.EXPENSE_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
    }
}
