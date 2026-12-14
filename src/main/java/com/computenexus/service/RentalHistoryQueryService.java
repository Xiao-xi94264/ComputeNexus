package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationApprovalRecord;
import com.computenexus.domain.ApplicationSnapshot;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.domain.Expense;
import com.computenexus.domain.ExpenseStatus;
import com.computenexus.dto.ApplicationApprovalRecordView;
import com.computenexus.dto.ApplicationSnapshotView;
import com.computenexus.dto.BudgetTransactionListItem;
import com.computenexus.dto.ExpenseDetail;
import com.computenexus.dto.PageQuery;
import com.computenexus.dto.PageResponse;
import com.computenexus.dto.RentalHistoryDetail;
import com.computenexus.dto.RentalHistoryExpenseCorrectionView;
import com.computenexus.dto.RentalHistoryExpenseView;
import com.computenexus.dto.RentalHistoryListItem;
import com.computenexus.mapper.ApplicationApprovalRecordRepository;
import com.computenexus.mapper.ApplicationSnapshotRepository;
import com.computenexus.mapper.BudgetTransactionRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import com.computenexus.mapper.ExpenseRepository;
import com.computenexus.mapper.TeamRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@Service
public class RentalHistoryQueryService {

    private final RentalHistoryAccessService accessService;
    private final ComputeApplicationRepository applicationRepository;
    private final ExpenseRepository expenseRepository;
    private final ExpenseQueryService expenseQueryService;
    private final ApplicationSnapshotRepository snapshotRepository;
    private final ApplicationApprovalRecordRepository approvalRecordRepository;
    private final BudgetTransactionRepository budgetTransactionRepository;
    private final TeamRepository teamRepository;

    public RentalHistoryQueryService(RentalHistoryAccessService accessService,
                                     ComputeApplicationRepository applicationRepository,
                                     ExpenseRepository expenseRepository,
                                     ExpenseQueryService expenseQueryService,
                                     ApplicationSnapshotRepository snapshotRepository,
                                     ApplicationApprovalRecordRepository approvalRecordRepository,
                                     BudgetTransactionRepository budgetTransactionRepository,
                                     TeamRepository teamRepository) {
        this.accessService = accessService;
        this.applicationRepository = applicationRepository;
        this.expenseRepository = expenseRepository;
        this.expenseQueryService = expenseQueryService;
        this.snapshotRepository = snapshotRepository;
        this.approvalRecordRepository = approvalRecordRepository;
        this.budgetTransactionRepository = budgetTransactionRepository;
        this.teamRepository = teamRepository;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResponse<RentalHistoryListItem> list(String teamIdRaw, String statusRaw, String projectIdRaw,
                                                    String applicantAccountIdRaw, String page, String pageSize,
                                                    HttpServletRequest request) {
        long teamId = parsePositiveId(teamIdRaw, "团队编号");
        Long requiredApplicant = accessService.requireListApplicantFilter(teamId, request);
        Long requestedApplicant = parseOptionalId(applicantAccountIdRaw, "申请人编号");
        if (requiredApplicant != null && requestedApplicant != null && !requiredApplicant.equals(requestedApplicant)) {
            throw new BizException(ErrorCode.TEAM_NOT_FOUND, "团队不存在或不可查看");
        }
        Long applicantFilter = requiredApplicant == null ? requestedApplicant : requiredApplicant;
        Long projectFilter = parseOptionalId(projectIdRaw, "项目编号");
        ComputeApplicationStatus statusFilter = parseStatus(statusRaw);
        PageQuery pagination = PageQuery.of(page, pageSize);

        long totalItems = applicationRepository.countTeamApplications(teamId, projectFilter, statusFilter, applicantFilter);
        List<ComputeApplication> applications = applicationRepository.findTeamApplications(
                teamId, projectFilter, statusFilter, applicantFilter, pagination.pageSize(), pagination.offset());
        Map<Long, ExpenseStatus> expenseStatuses = expenseRepository.findStatusesByApplicationIds(
                applications.stream().map(ComputeApplication::getId).toList());
        boolean simulatedBusinessData = simulatedBusinessData(teamId);
        List<RentalHistoryListItem> items = applications.stream()
                .map(application -> toListItem(application, expenseStatuses.get(application.getId()),
                        simulatedBusinessData))
                .toList();
        return new PageResponse<>(items, pagination.page(), pagination.pageSize(), totalItems,
                pagination.totalPages(totalItems));
    }

    /**
     * 读取一笔团队租借记录的详情：申请、适用快照、审批记录、费用结算结果与（仅负责人）关联预算流水。
     *
     * <p>路径团队、记录归属与当前账号权限由 {@link RentalHistoryAccessService#requireDetailRecord} 判定；
     * 快照取适用版本，报价与方案配置随后更新不改变已保存的快照。预算流水按当前账号是否负责人决定，
     * 普通成员只得到本人费用结果。
     *
     * <p>编号口径按两段分开：团队编号沿用列表入口的路径校验，非法取值返回
     * {@code INVALID_INPUT}；申请编号按详情行只声明的 {@code RENTAL_RECORD_NOT_FOUND} 处理，
     * 非法取值与记录不可见返回同一结果，编号格式不影响调用方能否据响应判断记录是否存在。
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RentalHistoryDetail detail(String teamIdRaw, String applicationIdRaw, HttpServletRequest request) {
        long teamId = parsePositiveId(teamIdRaw, "团队编号");
        long applicationId = parseRecordId(applicationIdRaw);
        RentalHistoryAccessService.RecordAccess access = accessService.requireDetailRecord(teamId, applicationId, request);
        ComputeApplication application = access.application();

        ApplicationSnapshot snapshot = snapshotRepository.findApplicableByApplicationId(applicationId).orElse(null);
        List<ApplicationApprovalRecord> approvals = approvalRecordRepository.findByApplicationId(applicationId);
        Expense expense = expenseRepository.findByApplicationId(applicationId).orElse(null);
        // 负责人恒得到流水字段（没有流水时为空数组），普通成员得到 null，由 NON_NULL 省略该字段。
        List<BudgetTransactionListItem> transactions = access.ownerScope()
                ? budgetTransactionRepository.findByComputeApplicationId(teamId, applicationId).stream()
                        .map(BudgetTransactionListItem::of).toList()
                : null;

        return new RentalHistoryDetail(application.getId(), application.getTeamId(), application.getProjectId(),
                application.getProjectName(), application.getApplicantAccountId(),
                application.getApplicantUsername(), application.getHandlerAccountId(), application.getOfferId(),
                application.getRequestedAmount(), application.getApprovedAmount(), application.getCurrency(),
                application.getRentalDurationHours(), application.getStatus(), application.getRecordedAt(),
                simulatedBusinessData(teamId),
                snapshot == null ? null : ApplicationSnapshotView.from(snapshot),
                approvals.stream().map(ApplicationApprovalRecordView::from).toList(),
                expense == null ? null : toExpenseView(expense),
                transactions);
    }

    /**
     * 组装费用结算结果：登记、明细、凭证与 8-7 的结算金额和更正记录同源。
     *
     * <p>确认金额、当前金额与更正记录直接取 {@link ExpenseQueryService#detailOf}：确认金额等于登记的
     * 实际费用，当前金额等于确认金额加各笔有效差额，尚未结算时两者都为空、响应省略。释放额度与操作编号
     * 取结算时固化的列，更正不重写它们，因此详情仍可按原结算记录重放（ADR 0022–0023）。
     *
     * <p>更正记录对负责人与本人是同一份（规格第 2 节「已结算」行）；负责人专有的预算流水不在本视图内，
     * 仍由详情顶层按查看范围裁剪。
     */
    private RentalHistoryExpenseView toExpenseView(Expense expense) {
        ExpenseDetail expenseDetail = expenseQueryService.detailOf(expense);
        boolean settled = expense.getStatus() == ExpenseStatus.SETTLED;
        List<RentalHistoryExpenseCorrectionView> corrections = expenseDetail.corrections() == null
                ? null
                : expenseDetail.corrections().stream().map(RentalHistoryExpenseCorrectionView::of).toList();
        return new RentalHistoryExpenseView(expense.getId(), expense.getApplicationId(),
                expense.getRegistrarAccountId(), expense.getRegistrarUsername(), expense.getCurrency(),
                expense.getActualAmount(), expense.getStatus(), expense.getReturnReason(), expense.getRecordedAt(),
                expenseDetail.originalConfirmedAmount(), expenseDetail.currentAmount(),
                settled ? expense.getReleasedAmount() : null,
                expense.getOperationNumber(), expense.getConfirmedAt(), expenseDetail.items(),
                expenseDetail.evidences(),
                corrections);
    }

    private RentalHistoryListItem toListItem(ComputeApplication application, ExpenseStatus expenseStatus,
                                             boolean simulatedBusinessData) {
        return new RentalHistoryListItem(application.getId(), application.getTeamId(), application.getProjectId(),
                application.getProjectName(), application.getApplicantAccountId(), application.getApplicantUsername(),
                application.getStatus(), application.getRequestedAmount(), application.getApprovedAmount(),
                application.getCurrency(), application.getRecordedAt(), simulatedBusinessData, expenseStatus);
    }

    /**
     * 读取团队的模拟业务数据标记：列表与详情都取所属团队的同一列，与费用登记经团队关联得到的标记同源。
     *
     * <p>{@code compute_application.team_id} 非空且外键指向 {@code team}，能读出申请就必然有对应团队，
     * 因此空值分支不可达；保留为不标注而不是伪造成普通数据，读取接口也不因数据异常改为失败响应。
     */
    private boolean simulatedBusinessData(long teamId) {
        return teamRepository.findSimulatedBusinessDataById(teamId).orElse(false);
    }

    private Long parseOptionalId(String raw, String field) {
        return raw == null || raw.isBlank() ? null : parsePositiveId(raw, field);
    }

    private ComputeApplicationStatus parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ComputeApplicationStatus.valueOf(raw.trim());
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.INVALID_INPUT, "状态取值不合法");
        }
    }

    private long parsePositiveId(String raw, String field) {
        Long id = positiveIdOrNull(raw);
        if (id == null) {
            throw new BizException(ErrorCode.INVALID_INPUT, field + "必须是正整数");
        }
        return id;
    }

    /**
     * 解析详情路径中的申请编号：非法取值与记录不可见返回同一结果，避免用编号格式探测记录是否存在。
     */
    private long parseRecordId(String raw) {
        Long id = positiveIdOrNull(raw);
        if (id == null) {
            throw new BizException(ErrorCode.RENTAL_RECORD_NOT_FOUND, "团队租借记录不存在或不可查看");
        }
        return id;
    }

    /**
     * 解析正整数编号：缺失、非数字与非正数都返回空，由调用方按各自入口的错误码拒绝。
     */
    private Long positiveIdOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long id = Long.parseLong(raw.trim());
            return id > 0 ? id : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
