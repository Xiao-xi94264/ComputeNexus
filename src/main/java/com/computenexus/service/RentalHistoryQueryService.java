package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationApprovalRecord;
import com.computenexus.domain.ApplicationSnapshot;
import com.computenexus.domain.BudgetTransaction;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.domain.Expense;
import com.computenexus.domain.ExpenseStatus;
import com.computenexus.dto.ApplicationApprovalRecordView;
import com.computenexus.dto.ApplicationSnapshotView;
import com.computenexus.dto.BudgetTransactionListItem;
import com.computenexus.dto.ExpenseEvidenceView;
import com.computenexus.dto.ExpenseItemView;
import com.computenexus.dto.PageQuery;
import com.computenexus.dto.PageResponse;
import com.computenexus.dto.RentalHistoryListItem;
import com.computenexus.dto.RentalRecordDetail;
import com.computenexus.dto.RentalRecordExpenseView;
import com.computenexus.mapper.ApplicationApprovalRecordRepository;
import com.computenexus.mapper.ApplicationSnapshotRepository;
import com.computenexus.mapper.BudgetTransactionRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import com.computenexus.mapper.ExpenseRepository;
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
    private final ApplicationSnapshotRepository snapshotRepository;
    private final ApplicationApprovalRecordRepository approvalRecordRepository;
    private final BudgetTransactionRepository budgetTransactionRepository;

    public RentalHistoryQueryService(RentalHistoryAccessService accessService,
                                     ComputeApplicationRepository applicationRepository,
                                     ExpenseRepository expenseRepository,
                                     ApplicationSnapshotRepository snapshotRepository,
                                     ApplicationApprovalRecordRepository approvalRecordRepository,
                                     BudgetTransactionRepository budgetTransactionRepository) {
        this.accessService = accessService;
        this.applicationRepository = applicationRepository;
        this.expenseRepository = expenseRepository;
        this.snapshotRepository = snapshotRepository;
        this.approvalRecordRepository = approvalRecordRepository;
        this.budgetTransactionRepository = budgetTransactionRepository;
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
        List<RentalHistoryListItem> items = applications.stream()
                .map(application -> toListItem(application, expenseStatuses.get(application.getId())))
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
     * <p>编号不合法与记录不可见返回同一结果：详情行只声明 {@code RENTAL_RECORD_NOT_FOUND}，
     * 编号格式不影响调用方能否据响应判断记录是否存在。
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RentalRecordDetail detail(String teamIdRaw, String applicationIdRaw, HttpServletRequest request) {
        long teamId = parseRecordId(teamIdRaw);
        long applicationId = parseRecordId(applicationIdRaw);
        RentalHistoryAccessService.RecordAccess access = accessService.requireDetailRecord(teamId, applicationId, request);
        ComputeApplication application = access.application();

        ApplicationSnapshot snapshot = snapshotRepository.findApplicableByApplicationId(applicationId).orElse(null);
        List<ApplicationApprovalRecord> approvals = approvalRecordRepository.findByApplicationId(applicationId);
        Expense expense = expenseRepository.findByApplicationId(applicationId).orElse(null);
        List<BudgetTransaction> transactions = access.ownerScope()
                ? budgetTransactionRepository.findByComputeApplicationId(teamId, applicationId)
                : List.of();

        return new RentalRecordDetail(application.getId(), application.getTeamId(), application.getProjectId(),
                application.getProjectName(), application.getApplicantAccountId(),
                application.getApplicantUsername(), application.getHandlerAccountId(), application.getOfferId(),
                application.getRequestedAmount(), application.getApprovedAmount(), application.getCurrency(),
                application.getRentalDurationHours(), application.getStatus(), application.getRecordedAt(),
                snapshot == null ? null : ApplicationSnapshotView.from(snapshot),
                approvals.stream().map(ApplicationApprovalRecordView::from).toList(),
                expense == null ? null : toExpenseView(expense),
                transactions.stream().map(BudgetTransactionListItem::of).toList());
    }

    /**
     * 组装费用结算结果：明细与凭证按登记顺序返回，确认金额与释放额度只取已保存的结算值。
     *
     * <p>确认金额等于登记的实际费用，释放额度取结算时固化的列；两者不按当前批准额度重算，
     * 追加预算审批改变额度后重放仍得到结算当时的值。尚未结算时两列为空，响应省略。
     */
    private RentalRecordExpenseView toExpenseView(Expense expense) {
        List<ExpenseItemView> items = expenseRepository.findItemsByExpenseId(expense.getId()).stream()
                .map(item -> new ExpenseItemView(item.getId(), item.getName(), item.getAmount()))
                .toList();
        List<ExpenseEvidenceView> evidences = expenseRepository.findEvidencesByExpenseId(expense.getId()).stream()
                .map(evidence -> new ExpenseEvidenceView(evidence.getId(), evidence.getEvidenceUrl(),
                        evidence.getRecordedAt()))
                .toList();
        boolean settled = expense.getStatus() == ExpenseStatus.SETTLED;
        return new RentalRecordExpenseView(expense.getId(), expense.getApplicationId(),
                expense.getRegistrarAccountId(), expense.getRegistrarUsername(), expense.getCurrency(),
                expense.getActualAmount(), expense.getStatus(), expense.getReturnReason(), expense.getRecordedAt(),
                settled ? expense.getActualAmount() : null,
                settled ? expense.getReleasedAmount() : null,
                expense.getOperationNumber(), expense.getConfirmedAt(), items, evidences);
    }

    private RentalHistoryListItem toListItem(ComputeApplication application, ExpenseStatus expenseStatus) {
        return new RentalHistoryListItem(application.getId(), application.getTeamId(), application.getProjectId(),
                application.getProjectName(), application.getApplicantAccountId(), application.getApplicantUsername(),
                application.getStatus(), application.getRequestedAmount(), application.getApprovedAmount(),
                application.getCurrency(), application.getRecordedAt(), expenseStatus);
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
        try {
            long id = Long.parseLong(raw.trim());
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // 与非正数使用同一个业务错误。
        }
        throw new BizException(ErrorCode.INVALID_INPUT, field + "必须是正整数");
    }

    /**
     * 解析详情路径中的编号：非法取值与记录不可见返回同一结果，避免用编号格式探测记录是否存在。
     */
    private long parseRecordId(String raw) {
        if (raw != null && !raw.isBlank()) {
            try {
                long id = Long.parseLong(raw.trim());
                if (id > 0) {
                    return id;
                }
            } catch (NumberFormatException ignored) {
                // 与非正数一并按不可查看处理。
            }
        }
        throw new BizException(ErrorCode.RENTAL_RECORD_NOT_FOUND, "团队租借记录不存在或不可查看");
    }
}
