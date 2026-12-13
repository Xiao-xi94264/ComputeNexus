package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationApprovalRecord;
import com.computenexus.domain.ApplicationDecisionAction;
import com.computenexus.domain.BudgetChangeType;
import com.computenexus.domain.BudgetObject;
import com.computenexus.domain.BudgetTransaction;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.domain.ProjectBudget;
import com.computenexus.domain.TeamBudget;
import com.computenexus.dto.ApplicationApprovalRecordView;
import com.computenexus.dto.ApplicationDecisionRequest;
import com.computenexus.dto.ApplicationDecisionResponse;
import com.computenexus.dto.ApplicationDetail;
import com.computenexus.mapper.ApplicationApprovalRecordRepository;
import com.computenexus.mapper.BudgetOccupationRepository;
import com.computenexus.mapper.BudgetTransactionRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 算力申请决策入口：批准、退回、拒绝共用同一入口、权限门禁、状态校验与审批记录写入（规格第 2.1 节）。
 *
 * <p>校验链（任一步失败即整体不写入，状态与预算保持原值）：动作取值合法；拒绝或退回原因必填；
 * 复用 {@link ApplicationApprovalAccessService#requireApprover} 的审批门禁
 * （不可见 404、可见但非所属团队负责人 403）；共享状态校验要求申请处于待审批，
 * 已拒绝、已取消、已结算等终态对任何审批动作返回 409 {@code INVALID_TRANSITION}；
 * 拒绝与退回在同一事务内写入审批记录（审批人、原因、操作编号）并流转状态，预算保持原值
 * （规格 2.1：拒绝变已拒绝、退回变待修改，两者都不改变预算）。
 *
 * <p>退回与拒绝共用同一状态校验：只有待审批能被退回，待修改、已拒绝、已取消等状态返回
 * 409 {@code INVALID_TRANSITION}，因此退回后的申请不能重复退回，也不能被拒绝或批准。
 * 退回后由原申请人经 {@code PUT /applications/{id}/resubmission} 用原编号重提（规格 2.1）。
 *
 * <p>批准分支（ADR 0016–0019）：先按 {@link ApplicationQuoteRecheckService} 核对申请所依据的
 * 报价——没有快照、原报价已到期或最新完整预计总费用超过申请金额时返回 409
 * {@code QUOTE_UPDATE_REQUIRED}，此步不写任何记录；通过后再按审批时的最新余额先校验团队
 * 可用预算，再校验项目剩余额度；任一不足返回 409 {@code INSUFFICIENT_BUDGET}，申请保持待审批。
 * 两项足够时在同一事务内流转状态、同额增加团队与项目占用、写入审批记录，并以同一操作编号
 * 写两条预算流水。团队预算行先于项目预算行锁定，竞争同一团队额度的审批按此顺序等待前一事务
 * 结束，后到者按最新余额判断。批准金额等于申请金额（规格第 5 节）。
 *
 * <p>操作编号为本票自定口径（规格第 5 节「自定，待复核」，经需求方确认）：
 * 每次审批动作生成一个 UUID，审批记录按它唯一，预算流水按「操作编号 + 预算对象」唯一。
 */
@Service
public class ApplicationDecisionService {

    private static final String ACTION_REQUIRED_MESSAGE = "动作取值不合法";

    private static final String REASON_REQUIRED_MESSAGE = "拒绝或退回必须填写原因";

    private static final String ACTION_NOT_SUPPORTED_MESSAGE = "该动作暂未支持";

    private static final String TRANSITION_NOT_ALLOWED_MESSAGE = "申请当前状态不允许该审批动作";

    private static final String TEAM_BUDGET_INSUFFICIENT_MESSAGE = "团队可用预算不足";

    private static final String PROJECT_BUDGET_INSUFFICIENT_MESSAGE = "项目剩余额度不足";

    private static final String OCCUPATION_WRITE_FAILED_MESSAGE = "预算占用写入失败";

    private final ApplicationApprovalAccessService applicationApprovalAccessService;

    private final ApplicationQuoteRecheckService applicationQuoteRecheckService;

    private final ApplicationRequestParser requestParser;

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationApprovalRecordRepository applicationApprovalRecordRepository;

    private final BudgetOccupationRepository budgetOccupationRepository;

    private final BudgetTransactionRepository budgetTransactionRepository;

    private final ClockProvider clockProvider;

    public ApplicationDecisionService(ApplicationApprovalAccessService applicationApprovalAccessService,
                                      ApplicationQuoteRecheckService applicationQuoteRecheckService,
                                      ApplicationRequestParser requestParser,
                                      ComputeApplicationRepository computeApplicationRepository,
                                      ApplicationApprovalRecordRepository applicationApprovalRecordRepository,
                                      BudgetOccupationRepository budgetOccupationRepository,
                                      BudgetTransactionRepository budgetTransactionRepository,
                                      ClockProvider clockProvider) {
        this.applicationApprovalAccessService = applicationApprovalAccessService;
        this.applicationQuoteRecheckService = applicationQuoteRecheckService;
        this.requestParser = requestParser;
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationApprovalRecordRepository = applicationApprovalRecordRepository;
        this.budgetOccupationRepository = budgetOccupationRepository;
        this.budgetTransactionRepository = budgetTransactionRepository;
        this.clockProvider = clockProvider;
    }

    /**
     * 处理一笔申请的审批动作，返回处理后的申请、本次审批记录与批准金额。
     *
     * @param applicationIdRaw 路径中的申请编号；非法与不可见同按 404 处理
     * @param request          动作与原因
     * @param accountId        当前登录账号编号，作为审批人；不能由请求指定
     * @throws BizException 动作缺失、未知或拒绝/退回原因为空返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}；
     *                      申请不存在或超出查看范围返回 {@link ErrorCode#APPLICATION_NOT_FOUND}；
     *                      可见但调用者不是所属团队负责人返回 {@link ErrorCode#APPLICATION_FORBIDDEN}；
     *                      申请不是待审批（含对终态或待修改的重复审批）返回 {@link ErrorCode#APPLICATION_INVALID_TRANSITION}；
     *                      批准时没有可核对的有效报价（无快照、原报价到期、最新报价换了币种）或
     *                      最新完整预计总费用超过申请金额返回 {@link ErrorCode#QUOTE_UPDATE_REQUIRED}；
     *                      批准时任一额度不足返回 {@link ErrorCode#INSUFFICIENT_BUDGET}
     */
    @Transactional
    public ApplicationDecisionResponse decide(String applicationIdRaw, ApplicationDecisionRequest request,
                                              long accountId) {
        long applicationId = requestParser.applicationId(applicationIdRaw);
        ApplicationDecisionAction action = parseAction(request == null ? null : request.getAction());
        String reason = normalizeReason(action, request == null ? null : request.getReason());

        // 门禁先于写入：复用 01 票审批门禁，不可见 404、可见但非负责人 403。
        ComputeApplication application =
                applicationApprovalAccessService.requireApprover(applicationId, accountId);

        // 共享状态校验：待修改或终态的申请无法执行审批动作。
        requirePendingApproval(application);

        return switch (action) {
            case APPROVE -> approve(application, accountId, reason);
            case RETURN -> recordDecision(application, action, accountId, reason,
                    ComputeApplicationStatus.PENDING_REVISION);
            case REJECT -> recordDecision(application, action, accountId, reason,
                    ComputeApplicationStatus.REJECTED);
            case CANCEL -> throw invalidInput(ACTION_NOT_SUPPORTED_MESSAGE);
        };
    }

    /**
     * 批准分支：最新两级余额足够时，在同一事务内流转状态、占用两级预算、写审批记录与流水。
     *
     * <p>团队预算先锁定并校验，项目预算随后；两项通过后才写入任何变更。任一额度不足、
     * 状态在并发中改变或写入失败都抛出异常，整个事务回滚，申请仍待审批、两级占用与流水
     * 保持原值（ADR 0016–0017）。
     */
    private ApplicationDecisionResponse approve(ComputeApplication application, long accountId, String reason) {
        // 报价核对先于任何预算读取与写入：原报价到期或最新费用超过申请金额时整体不写入。
        applicationQuoteRecheckService.requireQuoteUpToDate(application);

        BigDecimal approvedAmount = application.getRequestedAmount();

        // 最新余额：锁定团队预算行，竞争同一团队额度的审批在此排队。
        TeamBudget teamBudget = budgetOccupationRepository.lockTeamBudget(application.getTeamId())
                .orElseThrow(() -> insufficientBudget(TEAM_BUDGET_INSUFFICIENT_MESSAGE));
        if (teamBudget.availableBudget().compareTo(approvedAmount) < 0) {
            throw insufficientBudget(TEAM_BUDGET_INSUFFICIENT_MESSAGE);
        }

        // 团队通过后再锁定并校验项目上限：固定顺序同时避免交叉持锁。
        ProjectBudget projectBudget = budgetOccupationRepository
                .lockProjectBudget(application.getTeamId(), application.getProjectId())
                .orElseThrow(() -> insufficientBudget(PROJECT_BUDGET_INSUFFICIENT_MESSAGE));
        if (projectBudget.remainingLimit().compareTo(approvedAmount) < 0) {
            throw insufficientBudget(PROJECT_BUDGET_INSUFFICIENT_MESSAGE);
        }

        // 同时校验申请金额，避免申请在等待预算锁期间退回重提后仍按旧金额批准。
        if (computeApplicationRepository.approveIfPending(application.getId(), approvedAmount) == 0) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
        }

        BigDecimal teamOccupiedBefore = teamBudget.getOccupiedBudget();
        BigDecimal projectOccupiedBefore = projectBudget.getOccupiedBudget();
        if (budgetOccupationRepository.increaseTeamOccupied(teamBudget.getId(), approvedAmount) == 0
                || budgetOccupationRepository.increaseProjectOccupied(projectBudget.getId(), approvedAmount) == 0) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, OCCUPATION_WRITE_FAILED_MESSAGE);
        }

        String operationNumber = UUID.randomUUID().toString();
        Instant now = clockProvider.now();
        ApplicationApprovalRecord record = newRecord(application, accountId, ApplicationDecisionAction.APPROVE,
                approvedAmount, reason, operationNumber, now);
        record.setId(applicationApprovalRecordRepository.insert(record));

        // 同一次批准的两级占用共用操作编号，预算对象分别为团队与项目。
        budgetTransactionRepository.insert(new BudgetTransaction(operationNumber, application.getTeamId(),
                application.getProjectId(), application.getId(), BudgetObject.TEAM,
                BudgetChangeType.OCCUPY, teamOccupiedBefore, teamOccupiedBefore.add(approvedAmount), now));
        budgetTransactionRepository.insert(new BudgetTransaction(operationNumber, application.getTeamId(),
                application.getProjectId(), application.getId(), BudgetObject.PROJECT,
                BudgetChangeType.OCCUPY, projectOccupiedBefore, projectOccupiedBefore.add(approvedAmount), now));

        return handledResponse(application.getId(), record, approvedAmount);
    }

    /**
     * 写入一条审批记录并把申请流转到目标状态：退回转为待修改、拒绝转为已拒绝，
     * 两者都不改变预算（规格 2.1）。
     */
    private ApplicationDecisionResponse recordDecision(ComputeApplication application,
                                                       ApplicationDecisionAction action, long accountId,
                                                       String reason, ComputeApplicationStatus target) {
        int updated = computeApplicationRepository.updateStatusIfCurrent(application.getId(),
                ComputeApplicationStatus.PENDING_APPROVAL, target);
        if (updated == 0) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
        }

        ApplicationApprovalRecord record = newRecord(application, accountId, action,
                null, reason, UUID.randomUUID().toString(), clockProvider.now());
        record.setId(applicationApprovalRecordRepository.insert(record));
        return handledResponse(application.getId(), record, null);
    }

    /**
     * 组装一条审批记录：负责人自审标记按审批人是否处理本人申请确定，批准金额只在批准时有值。
     */
    private ApplicationApprovalRecord newRecord(ComputeApplication application, long accountId,
                                                ApplicationDecisionAction action, BigDecimal approvedAmount,
                                                String reason, String operationNumber, Instant recordedAt) {
        ApplicationApprovalRecord record = new ApplicationApprovalRecord();
        record.setApplicationId(application.getId());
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
     * 写入后回读申请并附上本次审批记录，使决策响应与详情接口同源。
     */
    private ApplicationDecisionResponse handledResponse(long applicationId, ApplicationApprovalRecord record,
                                                       BigDecimal approvedAmount) {
        ComputeApplication handled = computeApplicationRepository.findById(applicationId)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "申请流转后读取失败"));
        // 内嵌申请带同一份本次审批记录，避免客户端从 application.approvalRecords 读到空列表。
        return new ApplicationDecisionResponse(ApplicationDetail.from(handled, null, List.of(record)),
                ApplicationApprovalRecordView.from(record), approvedAmount);
    }

    private void requirePendingApproval(ComputeApplication application) {
        if (application.getStatus() != ComputeApplicationStatus.PENDING_APPROVAL) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
        }
    }

    private ApplicationDecisionAction parseAction(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(ACTION_REQUIRED_MESSAGE);
        }
        try {
            return ApplicationDecisionAction.valueOf(raw.trim());
        } catch (IllegalArgumentException e) {
            throw invalidInput(ACTION_REQUIRED_MESSAGE);
        }
    }

    private String normalizeReason(ApplicationDecisionAction action, String raw) {
        String reason = raw == null ? null : raw.trim();
        // 规格 2.1：拒绝或退回都要记录原因，两者沿用同一必填口径。
        if ((action == ApplicationDecisionAction.REJECT || action == ApplicationDecisionAction.RETURN)
                && (reason == null || reason.isEmpty())) {
            throw invalidInput(REASON_REQUIRED_MESSAGE);
        }
        return reason;
    }

    private BizException insufficientBudget(String message) {
        return new BizException(ErrorCode.INSUFFICIENT_BUDGET, message);
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.APPLICATION_INVALID_INPUT, message);
    }
}
