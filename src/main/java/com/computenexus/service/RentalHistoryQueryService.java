package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.domain.ExpenseStatus;
import com.computenexus.dto.PageQuery;
import com.computenexus.dto.PageResponse;
import com.computenexus.dto.RentalHistoryListItem;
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

    public RentalHistoryQueryService(RentalHistoryAccessService accessService,
                                     ComputeApplicationRepository applicationRepository,
                                     ExpenseRepository expenseRepository) {
        this.accessService = accessService;
        this.applicationRepository = applicationRepository;
        this.expenseRepository = expenseRepository;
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
}
