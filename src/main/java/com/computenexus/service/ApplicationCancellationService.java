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
import com.computenexus.dto.ApplicationCancellationRequest;
import com.computenexus.dto.ApplicationCancellationResponse;
import com.computenexus.dto.ApplicationDetail;
import com.computenexus.mapper.ApplicationApprovalRecordRepository;
import com.computenexus.mapper.BudgetOccupationRepository;
import com.computenexus.mapper.BudgetTransactionRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import com.computenexus.mapper.ExpenseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * 算力申请取消：未批准分支由原申请人取消，已批准分支由所属团队负责人核实未租借后取消。
 *
 * <p>权限口径（规格第 1、2.1 节）：申请不存在或超出查看范围返回 404
 * {@code APPLICATION_NOT_FOUND}（与详情、重提、决策入口同口径）。未批准申请只有原申请人
 * 可以取消，可见但不是原申请人返回 403 {@code FORBIDDEN}；已批准申请只有所属团队负责人
 * 可以取消，原申请人或其他可见成员返回 409 {@code INVALID_TRANSITION}（沿用 7-7 对已批准
 * 状态不开放取消的结果）。成员关系失效后原申请人与申请不再有查看关系，按不可见 404 处理。
 *
 * <p>未批准分支（7-7）：待审批与待修改转为已取消，原先没有占用，两级预算与流水保持原值，
 * 释放金额为零（规格 2.1「原先没有占用的申请不释放额度」）。
 *
 * <p>已批准分支（7-8）：负责人必须明确确认未发生租借。判定以库内业务记录为准——该申请已有
 * 费用登记，或状态已过已批准（待费用确认、已结算）——即使请求声明未租借也返回 409
 * {@code RENTAL_ALREADY_OCCURRED}，占用与流水保持原值。确认通过后在同一事务内流转已取消、
 * 同额释放团队与项目占用、写取消记录，并以同一操作编号写两条 {@code RELEASE} 流水
 * （ADR 0017、0020）。两级预算先锁定团队、再锁定项目，与批准占用保持同一加锁顺序。
 *
 * <p>重复或并发：状态流转以读取时的状态为期望值（{@code WHERE id = ? AND status = ?}），
 * 读取与写入之间被并发改变时影响 0 行，整个事务回滚（含取消记录与释放流水），不会重复释放。
 */
@Service
public class ApplicationCancellationService {

    private static final String REASON_REQUIRED_MESSAGE = "取消必须填写原因";

    private static final String APPLICANT_REQUIRED_MESSAGE = "只有原申请人可以取消该申请";

    private static final String TEAM_OWNER_REQUIRED_MESSAGE = "已批准申请的取消需要所属团队负责人办理";

    private static final String TRANSITION_NOT_ALLOWED_MESSAGE = "申请当前状态不允许取消";

    private static final String CONFIRMATION_REQUIRED_MESSAGE = "取消已批准申请必须确认未发生租借";

    private static final String RENTAL_ALREADY_OCCURRED_MESSAGE = "该申请已发生租借，不能取消";

    private static final String TEAM_BUDGET_MISSING_MESSAGE = "团队预算记录缺失，无法释放额度";

    private static final String PROJECT_BUDGET_MISSING_MESSAGE = "项目预算记录缺失，无法释放额度";

    private static final String OCCUPATION_INCONSISTENT_MESSAGE = "预算占用低于应释放金额";

    private static final String APPROVED_AMOUNT_MISSING_MESSAGE = "批准金额缺失，无法释放额度";

    private static final String RELEASE_WRITE_FAILED_MESSAGE = "预算释放写入失败";

    /** 未批准申请原先没有占用，释放金额为零（规格 2.1）。 */
    private static final BigDecimal ZERO_RELEASED_AMOUNT = new BigDecimal("0.00");

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationApprovalRecordRepository applicationApprovalRecordRepository;

    private final ApplicationViewScope applicationViewScope;

    private final ApplicationRequestParser requestParser;

    private final PermissionService permissionService;

    private final ExpenseRepository expenseRepository;

    private final BudgetOccupationRepository budgetOccupationRepository;

    private final BudgetTransactionRepository budgetTransactionRepository;

    private final ClockProvider clockProvider;

    public ApplicationCancellationService(ComputeApplicationRepository computeApplicationRepository,
                                          ApplicationApprovalRecordRepository applicationApprovalRecordRepository,
                                          ApplicationViewScope applicationViewScope,
                                          ApplicationRequestParser requestParser,
                                          PermissionService permissionService,
                                          ExpenseRepository expenseRepository,
                                          BudgetOccupationRepository budgetOccupationRepository,
                                          BudgetTransactionRepository budgetTransactionRepository,
                                          ClockProvider clockProvider) {
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationApprovalRecordRepository = applicationApprovalRecordRepository;
        this.applicationViewScope = applicationViewScope;
        this.requestParser = requestParser;
        this.permissionService = permissionService;
        this.expenseRepository = expenseRepository;
        this.budgetOccupationRepository = budgetOccupationRepository;
        this.budgetTransactionRepository = budgetTransactionRepository;
        this.clockProvider = clockProvider;
    }

    /**
     * 取消一笔申请，返回已取消的申请、本次取消记录与释放金额。
     *
     * @param applicationIdRaw 路径中的申请编号；非法与不可见同按 404 处理
     * @param request          取消原因；已批准时另含负责人确认未租借
     * @param accountId        当前登录账号编号，不能由请求指定
     * @throws BizException 原因缺失或空白返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}；
     *                      申请不存在、超出查看范围或原申请人已失去查看权限返回
     *                      {@link ErrorCode#APPLICATION_NOT_FOUND}；
     *                      未批准申请可见但不是原申请人返回 {@link ErrorCode#APPLICATION_FORBIDDEN}；
     *                      已批准取消未确认未租借返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}；
     *                      已发生租借返回 {@link ErrorCode#RENTAL_ALREADY_OCCURRED}；
     *                      已批准申请可见但不是所属团队负责人，或当前状态不允许取消（含重复取消）
     *                      返回 {@link ErrorCode#APPLICATION_INVALID_TRANSITION}
     */
    @Transactional
    public ApplicationCancellationResponse cancel(String applicationIdRaw, ApplicationCancellationRequest request,
                                                  long accountId) {
        long applicationId = requestParser.applicationId(applicationIdRaw);
        // 入参先校验：与提交、重提、决策入口的既有顺序一致，非法输入不触碰任何记录。
        String reason = normalizeReason(request == null ? null : request.getReason());

        ComputeApplication application = computeApplicationRepository.findById(applicationId)
                .orElseThrow(requestParser::applicationNotFound);
        if (!applicationViewScope.canView(application, accountId)) {
            throw requestParser.applicationNotFound();
        }

        return switch (application.getStatus()) {
            case PENDING_APPROVAL, PENDING_REVISION ->
                    cancelUnapproved(application, accountId, reason);
            case APPROVED -> cancelApproved(application, request, accountId, reason);
            // 状态已过已批准：库内业务记录表明租借已发生，优先于请求声明与状态流转冲突。
            case PENDING_EXPENSE_CONFIRMATION, SETTLED -> throw rentalAlreadyOccurred();
            // 已拒绝、已取消与各终态都不能再取消。
            case REJECTED, CANCELLED -> throw transitionNotAllowed();
        };
    }

    /**
     * 未批准分支（7-7）：只有原申请人可以取消待审批或待修改的申请，
     * 状态流转后写一条取消记录，预算与流水保持原值、释放金额为零。
     */
    private ApplicationCancellationResponse cancelUnapproved(ComputeApplication application, long accountId,
                                                             String reason) {
        if (application.getApplicantAccountId() == null || application.getApplicantAccountId() != accountId) {
            throw new BizException(ErrorCode.APPLICATION_FORBIDDEN, APPLICANT_REQUIRED_MESSAGE);
        }

        // 流转由数据库谓词限定当前状态：读取与写入之间状态被并发改变时 0 行，
        // 整个事务回滚（含随后才写入的取消记录），不产生半条记录。
        int updated = computeApplicationRepository.updateStatusIfCurrent(application.getId(),
                application.getStatus(), ComputeApplicationStatus.CANCELLED);
        if (updated == 0) {
            throw transitionNotAllowed();
        }

        ApplicationApprovalRecord record = newCancellationRecord(application.getId(), accountId, reason,
                UUID.randomUUID().toString(), clockProvider.now());
        record.setId(applicationApprovalRecordRepository.insert(record));

        return response(application.getId(), record, ZERO_RELEASED_AMOUNT);
    }

    /**
     * 已批准分支（7-8）：所属团队负责人确认未租借后取消，并同额释放两级占用。
     *
     * <p>先看库内业务记录，再校验请求的确认字段：已有费用登记或状态已过已批准时返回
     * {@code RENTAL_ALREADY_OCCURRED}，请求声明不能覆盖。释放金额取该申请仍占用的批准金额，
     * 团队预算行先锁定、项目预算行随后；两项都确认足额后才流转状态、减少占用、写记录与流水。
     */
    private ApplicationCancellationResponse cancelApproved(ComputeApplication application,
                                                           ApplicationCancellationRequest request,
                                                           long accountId, String reason) {
        if (!permissionService.isTeamOwner(application.getTeamId(), accountId)) {
            // 沿用 7-7：已批准状态对原申请人及其他可见成员不开放取消。
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TEAM_OWNER_REQUIRED_MESSAGE);
        }
        if (expenseRepository.existsByApplicationId(application.getId())) {
            throw rentalAlreadyOccurred();
        }
        // 已批准取消必须由负责人明确确认未租借；缺失或为否都按输入不合法拒绝。
        if (!Boolean.TRUE.equals(request == null ? null : request.getConfirmedNoRental())) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_INPUT, CONFIRMATION_REQUIRED_MESSAGE);
        }

        BigDecimal releasedAmount = application.getApprovedAmount();
        if (releasedAmount == null || releasedAmount.signum() <= 0) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, APPROVED_AMOUNT_MISSING_MESSAGE);
        }

        // 最新余额：锁定团队预算行，竞争同一团队额度的批准与取消在此排队。
        TeamBudget teamBudget = budgetOccupationRepository.lockTeamBudget(application.getTeamId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, TEAM_BUDGET_MISSING_MESSAGE));
        if (teamBudget.getOccupiedBudget().compareTo(releasedAmount) < 0) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, OCCUPATION_INCONSISTENT_MESSAGE);
        }
        // 团队锁定后再锁定并校验项目占用：固定「团队先于项目」的加锁顺序。
        ProjectBudget projectBudget = budgetOccupationRepository
                .lockProjectBudget(application.getTeamId(), application.getProjectId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, PROJECT_BUDGET_MISSING_MESSAGE));
        if (projectBudget.getOccupiedBudget().compareTo(releasedAmount) < 0) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, OCCUPATION_INCONSISTENT_MESSAGE);
        }

        // 状态谓词拦住并发登记费用或重复取消：0 行时整个事务回滚，不释放任何额度。
        if (computeApplicationRepository.updateStatusIfCurrent(application.getId(),
                ComputeApplicationStatus.APPROVED, ComputeApplicationStatus.CANCELLED) == 0) {
            throw concurrentStateConflict(application.getId());
        }

        BigDecimal teamOccupiedBefore = teamBudget.getOccupiedBudget();
        BigDecimal projectOccupiedBefore = projectBudget.getOccupiedBudget();
        if (budgetOccupationRepository.decreaseTeamOccupied(teamBudget.getId(), releasedAmount) == 0
                || budgetOccupationRepository.decreaseProjectOccupied(projectBudget.getId(), releasedAmount) == 0) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, RELEASE_WRITE_FAILED_MESSAGE);
        }

        String operationNumber = UUID.randomUUID().toString();
        Instant now = clockProvider.now();
        // 取消动作的负责人自审恒为否：自审只适用于负责人以审批身份处理本人申请。
        ApplicationApprovalRecord record = newCancellationRecord(application.getId(), accountId, reason,
                operationNumber, now);
        record.setId(applicationApprovalRecordRepository.insert(record));

        // 同一次释放的两级流水共用操作编号，预算对象分别为团队与项目。
        budgetTransactionRepository.insert(new BudgetTransaction(operationNumber, application.getTeamId(),
                application.getProjectId(), application.getId(), BudgetObject.TEAM,
                BudgetChangeType.RELEASE, teamOccupiedBefore, teamOccupiedBefore.subtract(releasedAmount), now));
        budgetTransactionRepository.insert(new BudgetTransaction(operationNumber, application.getTeamId(),
                application.getProjectId(), application.getId(), BudgetObject.PROJECT,
                BudgetChangeType.RELEASE, projectOccupiedBefore,
                projectOccupiedBefore.subtract(releasedAmount), now));

        return response(application.getId(), record, releasedAmount);
    }

    /**
     * 组装一条取消记录：办理人为本次调用账号，负责人自审恒为否（取消不是负责人审批），
     * 取消不产生批准金额；操作编号与记录时间由调用方给定，使审批记录与两条释放流水同源。
     */
    private ApplicationApprovalRecord newCancellationRecord(long applicationId, long accountId, String reason,
                                                            String operationNumber, Instant recordedAt) {
        ApplicationApprovalRecord record = new ApplicationApprovalRecord();
        record.setApplicationId(applicationId);
        record.setOperationNumber(operationNumber);
        record.setAction(ApplicationDecisionAction.CANCEL);
        record.setApproverAccountId(accountId);
        record.setOwnerSelfReview(false);
        record.setApprovedAmount(null);
        record.setReason(reason);
        record.setRecordedAt(recordedAt);
        return record;
    }

    /**
     * 写入后回读申请并附上该申请的全部审批记录，使取消响应与详情接口同源。
     */
    private ApplicationCancellationResponse response(long applicationId, ApplicationApprovalRecord record,
                                                     BigDecimal releasedAmount) {
        ComputeApplication cancelled = computeApplicationRepository.findById(applicationId)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "申请流转后读取失败"));
        return new ApplicationCancellationResponse(
                ApplicationDetail.from(cancelled, null,
                        applicationApprovalRecordRepository.findByApplicationId(applicationId)),
                ApplicationApprovalRecordView.from(record), releasedAmount);
    }

    private BizException rentalAlreadyOccurred() {
        return new BizException(ErrorCode.RENTAL_ALREADY_OCCURRED, RENTAL_ALREADY_OCCURRED_MESSAGE);
    }

    /**
     * 状态谓词未写入时的二次判定：并发费用登记可能已提交，此时按已租借返回；
     * 其余情况（重复取消、并发流转）按状态冲突返回。
     */
    private BizException concurrentStateConflict(long applicationId) {
        if (expenseRepository.existsByApplicationId(applicationId)) {
            return rentalAlreadyOccurred();
        }
        ComputeApplicationStatus current = computeApplicationRepository.findById(applicationId)
                .map(ComputeApplication::getStatus)
                .orElse(ComputeApplicationStatus.CANCELLED);
        if (current == ComputeApplicationStatus.PENDING_EXPENSE_CONFIRMATION
                || current == ComputeApplicationStatus.SETTLED) {
            return rentalAlreadyOccurred();
        }
        return transitionNotAllowed();
    }

    private BizException transitionNotAllowed() {
        return new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
    }

    private String normalizeReason(String raw) {
        String reason = raw == null ? null : raw.trim();
        if (reason == null || reason.isEmpty()) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_INPUT, REASON_REQUIRED_MESSAGE);
        }
        return reason;
    }
}
