package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationApprovalRecord;
import com.computenexus.domain.ApplicationChange;
import com.computenexus.domain.ApplicationChangeStatus;
import com.computenexus.domain.ApplicationDecisionAction;
import com.computenexus.domain.ApplicationSnapshot;
import com.computenexus.domain.BudgetChangeType;
import com.computenexus.domain.BudgetObject;
import com.computenexus.domain.BudgetTransaction;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ProjectBudget;
import com.computenexus.domain.TeamBudget;
import com.computenexus.dto.ApplicationApprovalRecordView;
import com.computenexus.dto.ApplicationChangeDecisionRequest;
import com.computenexus.dto.ApplicationChangeDecisionResponse;
import com.computenexus.dto.ApplicationChangeView;
import com.computenexus.dto.ApplicationDetail;
import com.computenexus.mapper.ApplicationApprovalRecordRepository;
import com.computenexus.mapper.ApplicationChangeRepository;
import com.computenexus.mapper.ApplicationSnapshotRepository;
import com.computenexus.mapper.BudgetOccupationRepository;
import com.computenexus.mapper.BudgetTransactionRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * 申请变更决策：批准、拒绝或取消一项待审批变更（规格第 4 节变更 decisions 接口）。
 *
 * <p>校验顺序（任一步失败即整体不写入）：编号与动作合法；拒绝与取消原因必填；申请可见
 * （不可见 404 {@code APPLICATION_NOT_FOUND}）；变更属于该申请（否则 404 {@code CHANGE_NOT_FOUND}）；
 * 调用者具备该动作的权限（可见但无权限 403 {@code FORBIDDEN}）；变更仍待审批
 * （已处理或并发处理返回 409 {@code INVALID_TRANSITION}）。
 *
 * <p>权限沿用规格第 1、4 节：批准与拒绝由所属团队负责人办理；取消由提交人本人或接手的
 * 负责人发起（申请人或当前经办人，负责人本身亦可）。
 *
 * <p>批准分支（ADR 0016–0017）：按审批时的最新两级余额先校验团队可用预算、再校验项目
 * 剩余额度，只对追加差额增加批准金额与两级占用——原占用与首次批准的流水保持不变。
 * 团队预算行先于项目预算行锁定，与 05、6-5 的加锁顺序一致，竞争同一额度的追加审批在此排队。
 * 通过后在同一事务内流转变更状态、增加批准金额与两级占用、写审批记录，并以同一操作编号
 * 写两条 {@code OCCUPY} 流水。申请状态保持不变：待费用确认的申请在追加批准后仍待费用确认。
 *
 * <p>拒绝与取消只流转变更状态并写一条审批记录：原批准额度、两级占用、预算流水与申请状态
 * 都保持原值（规格 2.2）。
 */
@Service
public class ApplicationChangeDecisionService {

    private static final String ACTION_REQUIRED_MESSAGE = "动作取值不合法";

    private static final String ACTION_NOT_SUPPORTED_MESSAGE = "该动作暂未支持";

    private static final String REASON_REQUIRED_MESSAGE = "拒绝或取消必须填写原因";

    private static final String TRANSITION_NOT_ALLOWED_MESSAGE = "申请变更当前状态不允许该处理动作";

    private static final String APPLICATION_TRANSITION_NOT_ALLOWED_MESSAGE = "申请当前状态不允许追加预算审批";

    private static final String TEAM_BUDGET_INSUFFICIENT_MESSAGE = "团队可用预算不足";

    private static final String PROJECT_BUDGET_INSUFFICIENT_MESSAGE = "项目剩余额度不足";

    private static final String SUPPLEMENTAL_AMOUNT_MISSING_MESSAGE = "申请变更缺少追加金额";

    private static final String REASON_TOO_LONG_MESSAGE = "原因过长";

    /** 与 {@code approval_record.reason} 的列宽一致。 */
    private static final int REASON_MAX_LENGTH = 500;

    private static final String OCCUPATION_WRITE_FAILED_MESSAGE = "预算占用写入失败";

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationChangeRepository applicationChangeRepository;

    private final ApplicationApprovalRecordRepository applicationApprovalRecordRepository;

    private final ApplicationSnapshotRepository applicationSnapshotRepository;

    private final BudgetOccupationRepository budgetOccupationRepository;

    private final BudgetTransactionRepository budgetTransactionRepository;

    private final ApplicationApprovalAccessService applicationApprovalAccessService;

    private final ApplicationChangeAccessService applicationChangeAccessService;

    private final ApplicationViewScope applicationViewScope;

    private final ApplicationRequestParser requestParser;

    private final ClockProvider clockProvider;

    public ApplicationChangeDecisionService(ComputeApplicationRepository computeApplicationRepository,
                                            ApplicationChangeRepository applicationChangeRepository,
                                            ApplicationApprovalRecordRepository applicationApprovalRecordRepository,
                                            ApplicationSnapshotRepository applicationSnapshotRepository,
                                            BudgetOccupationRepository budgetOccupationRepository,
                                            BudgetTransactionRepository budgetTransactionRepository,
                                            ApplicationApprovalAccessService applicationApprovalAccessService,
                                            ApplicationChangeAccessService applicationChangeAccessService,
                                            ApplicationViewScope applicationViewScope,
                                            ApplicationRequestParser requestParser,
                                            ClockProvider clockProvider) {
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationChangeRepository = applicationChangeRepository;
        this.applicationApprovalRecordRepository = applicationApprovalRecordRepository;
        this.applicationSnapshotRepository = applicationSnapshotRepository;
        this.budgetOccupationRepository = budgetOccupationRepository;
        this.budgetTransactionRepository = budgetTransactionRepository;
        this.applicationApprovalAccessService = applicationApprovalAccessService;
        this.applicationChangeAccessService = applicationChangeAccessService;
        this.applicationViewScope = applicationViewScope;
        this.requestParser = requestParser;
        this.clockProvider = clockProvider;
    }

    /**
     * 处理一项申请变更，返回处理后的变更、申请、本次审批记录与本次批准额度。
     *
     * @param applicationIdRaw 路径中的申请编号；非法与不可见同按 404 处理
     * @param changeIdRaw      路径中的变更编号；非法、不存在或不属于该申请同按 404 处理
     * @param request          动作与原因
     * @param accountId        当前登录账号编号，不能由请求指定
     * @throws BizException 动作缺失、未知、退回或拒绝/取消原因为空返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}；
     *                      申请不存在或超出查看范围返回 {@link ErrorCode#APPLICATION_NOT_FOUND}；
     *                      变更不存在或不属于该申请返回 {@link ErrorCode#CHANGE_NOT_FOUND}；
     *                      可见但无该动作的权限返回 {@link ErrorCode#APPLICATION_FORBIDDEN}；
     *                      变更已处理或申请已不可追加返回 {@link ErrorCode#APPLICATION_INVALID_TRANSITION}；
     *                      批准时任一额度不足返回 {@link ErrorCode#INSUFFICIENT_BUDGET}
     */
    @Transactional
    public ApplicationChangeDecisionResponse decide(String applicationIdRaw, String changeIdRaw,
                                                    ApplicationChangeDecisionRequest request, long accountId) {
        long applicationId = requestParser.applicationId(applicationIdRaw);
        long changeId = requestParser.changeId(changeIdRaw);
        ApplicationDecisionAction action = parseAction(request == null ? null : request.getAction());
        String reason = normalizeReason(action, request == null ? null : request.getReason());

        // 批准与拒绝复用 01 票审批门禁（不可见 404、可见但非所属团队负责人 403）；
        // 取消由提交人发起，按查看范围与提交人身份判定。
        ComputeApplication application = action == ApplicationDecisionAction.CANCEL
                ? requireVisibleApplication(applicationId, accountId)
                : applicationApprovalAccessService.requireApprover(applicationId, accountId);
        ApplicationChange change = applicationChangeRepository.findByIdAndApplicationId(changeId, applicationId)
                .orElseThrow(requestParser::changeNotFound);

        if (action == ApplicationDecisionAction.CANCEL) {
            applicationChangeAccessService.requireSubmitter(application, accountId);
        }
        requirePendingChange(change);

        return switch (action) {
            case APPROVE -> approve(application, change, accountId, reason);
            case REJECT -> recordDecision(application, change, ApplicationDecisionAction.REJECT, accountId,
                    reason, ApplicationChangeStatus.REJECTED);
            case CANCEL -> recordDecision(application, change, ApplicationDecisionAction.CANCEL, accountId,
                    reason, ApplicationChangeStatus.CANCELLED);
            case RETURN -> throw invalidInput(ACTION_NOT_SUPPORTED_MESSAGE);
        };
    }

    /**
     * 批准分支：按最新两级余额校验追加差额，只占用差额并累加批准金额（规格 2.2、ADR 0016–0017）。
     *
     * <p>团队预算先锁定并校验，项目预算随后；两项通过后才写入任何变更。任一额度不足、
     * 变更或申请状态在并发中改变、写入失败都抛出异常，整个事务回滚：变更仍待审批，
     * 申请批准金额、两级占用、审批记录与流水保持原值。
     */
    private ApplicationChangeDecisionResponse approve(ComputeApplication application, ApplicationChange change,
                                                      long accountId, String reason) {
        // 申请仍须处于可追加状态：等待预算锁期间被取消或结算时不再追加额度。
        applicationChangeAccessService.requireSupplementable(application);

        BigDecimal supplementalAmount = change.getSupplementalAmount();
        if (supplementalAmount == null || supplementalAmount.signum() <= 0) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, SUPPLEMENTAL_AMOUNT_MISSING_MESSAGE);
        }

        // 最新余额：锁定团队预算行，竞争同一团队额度的批准、追加与取消在此排队。
        TeamBudget teamBudget = budgetOccupationRepository.lockTeamBudget(application.getTeamId())
                .orElseThrow(() -> insufficientBudget(TEAM_BUDGET_INSUFFICIENT_MESSAGE));
        if (teamBudget.availableBudget().compareTo(supplementalAmount) < 0) {
            throw insufficientBudget(TEAM_BUDGET_INSUFFICIENT_MESSAGE);
        }

        // 团队通过后再锁定并校验项目上限：固定「团队先于项目」的加锁顺序。
        ProjectBudget projectBudget = budgetOccupationRepository
                .lockProjectBudget(application.getTeamId(), application.getProjectId())
                .orElseThrow(() -> insufficientBudget(PROJECT_BUDGET_INSUFFICIENT_MESSAGE));
        if (projectBudget.remainingLimit().compareTo(supplementalAmount) < 0) {
            throw insufficientBudget(PROJECT_BUDGET_INSUFFICIENT_MESSAGE);
        }

        // 状态谓词：重复或并发处理时 0 行，整个事务回滚，不重复占用。
        if (applicationChangeRepository.decideIfPending(change.getId(), ApplicationChangeStatus.APPROVED) == 0) {
            throw transitionNotAllowed();
        }
        // 只对差额增加批准金额，申请状态不变；申请在等待锁期间离开可追加状态时 0 行。
        if (computeApplicationRepository.increaseApprovedAmount(application.getId(), supplementalAmount) == 0) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION,
                    APPLICATION_TRANSITION_NOT_ALLOWED_MESSAGE);
        }

        BigDecimal teamOccupiedBefore = teamBudget.getOccupiedBudget();
        BigDecimal projectOccupiedBefore = projectBudget.getOccupiedBudget();
        if (budgetOccupationRepository.increaseTeamOccupied(teamBudget.getId(), supplementalAmount) == 0
                || budgetOccupationRepository.increaseProjectOccupied(projectBudget.getId(), supplementalAmount) == 0) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, OCCUPATION_WRITE_FAILED_MESSAGE);
        }

        String operationNumber = UUID.randomUUID().toString();
        Instant now = clockProvider.now();
        ApplicationApprovalRecord record = newRecord(application, change, ApplicationDecisionAction.APPROVE,
                accountId, supplementalAmount, reason, operationNumber, now);
        record.setId(applicationApprovalRecordRepository.insert(record));

        // 同一次追加的两级流水共用操作编号，预算对象分别为团队与项目，变动前后只差本次差额。
        budgetTransactionRepository.insert(new BudgetTransaction(operationNumber, application.getTeamId(),
                application.getProjectId(), application.getId(), BudgetObject.TEAM, BudgetChangeType.OCCUPY,
                teamOccupiedBefore, teamOccupiedBefore.add(supplementalAmount), now));
        budgetTransactionRepository.insert(new BudgetTransaction(operationNumber, application.getTeamId(),
                application.getProjectId(), application.getId(), BudgetObject.PROJECT, BudgetChangeType.OCCUPY,
                projectOccupiedBefore, projectOccupiedBefore.add(supplementalAmount), now));

        return response(application.getId(), change.getId(), record, supplementalAmount);
    }

    /**
     * 拒绝与取消分支：只流转变更状态并写一条审批记录，申请状态、批准额度与两级占用不变（规格 2.2）。
     */
    private ApplicationChangeDecisionResponse recordDecision(ComputeApplication application, ApplicationChange change,
                                                             ApplicationDecisionAction action, long accountId,
                                                             String reason, ApplicationChangeStatus target) {
        if (applicationChangeRepository.decideIfPending(change.getId(), target) == 0) {
            throw transitionNotAllowed();
        }

        ApplicationApprovalRecord record = newRecord(application, change, action, accountId, null, reason,
                UUID.randomUUID().toString(), clockProvider.now());
        record.setId(applicationApprovalRecordRepository.insert(record));
        return response(application.getId(), change.getId(), record, null);
    }

    /**
     * 取消分支的查看范围判定：申请不存在与超出查看范围返回同一结果（与详情、决策入口同口径）。
     */
    private ComputeApplication requireVisibleApplication(long applicationId, long accountId) {
        ComputeApplication application = computeApplicationRepository.findById(applicationId)
                .orElseThrow(requestParser::applicationNotFound);
        if (!applicationViewScope.canView(application, accountId)) {
            throw requestParser.applicationNotFound();
        }
        return application;
    }

    /**
     * 组装一条变更审批记录：关联本次变更，批准金额只在批准时有值（记本次追加差额），
     * 负责人自审按审批人是否处理本人申请确定。
     */
    private ApplicationApprovalRecord newRecord(ComputeApplication application, ApplicationChange change,
                                                ApplicationDecisionAction action, long accountId,
                                                BigDecimal approvedAmount, String reason,
                                                String operationNumber, Instant recordedAt) {
        ApplicationApprovalRecord record = new ApplicationApprovalRecord();
        record.setApplicationId(application.getId());
        record.setApplicationChangeId(change.getId());
        record.setOperationNumber(operationNumber);
        record.setAction(action);
        record.setApproverAccountId(accountId);
        record.setOwnerSelfReview(application.getApplicantAccountId() != null
                && application.getApplicantAccountId() == accountId);
        record.setApprovedAmount(approvedAmount);
        record.setReason(reason);
        record.setRecordedAt(recordedAt);
        return record;
    }

    /**
     * 写入后回读变更与申请，附上适用快照、审批记录与该申请的全部变更，使响应与详情接口同源。
     */
    private ApplicationChangeDecisionResponse response(long applicationId, long changeId,
                                                       ApplicationApprovalRecord record,
                                                       BigDecimal approvedAmount) {
        ComputeApplication handled = computeApplicationRepository.findById(applicationId)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "申请流转后读取失败"));
        ApplicationChange handledChange = applicationChangeRepository.findById(changeId)
                .orElseThrow(requestParser::changeNotFound);
        ApplicationSnapshot snapshot = applicationSnapshotRepository.findLatestByApplicationId(applicationId)
                .orElse(null);
        ApplicationDetail detail = ApplicationDetail.from(handled, snapshot,
                applicationApprovalRecordRepository.findByApplicationId(applicationId),
                applicationChangeRepository.findByApplicationId(applicationId));
        return new ApplicationChangeDecisionResponse(ApplicationChangeView.from(handledChange), detail,
                ApplicationApprovalRecordView.from(record), approvedAmount);
    }

    private void requirePendingChange(ApplicationChange change) {
        if (change.getStatus() != ApplicationChangeStatus.PENDING_APPROVAL) {
            throw transitionNotAllowed();
        }
    }

    private ApplicationDecisionAction parseAction(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(ACTION_REQUIRED_MESSAGE);
        }
        ApplicationDecisionAction action;
        try {
            action = ApplicationDecisionAction.valueOf(raw.trim());
        } catch (IllegalArgumentException e) {
            throw invalidInput(ACTION_REQUIRED_MESSAGE);
        }
        return action;
    }

    private String normalizeReason(ApplicationDecisionAction action, String raw) {
        String reason = raw == null ? null : raw.trim();
        if ((action == ApplicationDecisionAction.REJECT || action == ApplicationDecisionAction.CANCEL)
                && (reason == null || reason.isEmpty())) {
            throw invalidInput(REASON_REQUIRED_MESSAGE);
        }
        // 列宽一致：超长原因按输入不合法拒绝，而不是让写库失败变成 500。
        if (reason != null && reason.length() > REASON_MAX_LENGTH) {
            throw invalidInput(REASON_TOO_LONG_MESSAGE);
        }
        return reason;
    }

    private BizException insufficientBudget(String message) {
        return new BizException(ErrorCode.INSUFFICIENT_BUDGET, message);
    }

    private BizException transitionNotAllowed() {
        return new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.APPLICATION_INVALID_INPUT, message);
    }
}
