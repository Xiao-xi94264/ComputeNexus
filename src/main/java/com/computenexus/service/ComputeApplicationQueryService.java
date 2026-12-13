package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationSnapshot;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.dto.ApplicationDetail;
import com.computenexus.dto.ApplicationListItem;
import com.computenexus.dto.PageQuery;
import com.computenexus.dto.PageResponse;
import com.computenexus.mapper.ApplicationApprovalRecordRepository;
import com.computenexus.mapper.ApplicationChangeRepository;
import com.computenexus.mapper.ApplicationSnapshotRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import com.computenexus.mapper.TeamRepository;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 团队算力申请查询。
 *
 * <p>查看范围由调用者在所属团队内的身份决定，身份只来自会话中的账号编号：
 * 团队负责人看到所属团队的全部申请；有效成员只看到本人提交的申请；
 * 既非负责人也非有效成员时拒绝，管理员标记本身不扩大范围。
 *
 * <p>团队负责人在本团队内始终按负责人范围查看，即使同时存在成员关系。
 */
@Service
public class ComputeApplicationQueryService {

    private static final String TEAM_NOT_FOUND_MESSAGE = "团队不存在";

    private static final String TEAM_ID_MESSAGE = "团队编号必须是正整数";

    private static final String PROJECT_ID_MESSAGE = "项目编号必须是正整数";

    private static final String STATUS_MESSAGE = "状态取值不合法";

    private static final String TEAM_SCOPE_REQUIRED_MESSAGE = "需要所属团队的负责人或有效成员权限";

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationSnapshotRepository applicationSnapshotRepository;

    private final ApplicationApprovalRecordRepository applicationApprovalRecordRepository;

    private final ApplicationChangeRepository applicationChangeRepository;

    private final TeamRepository teamRepository;

    private final PermissionService permissionService;

    private final ApplicationViewScope applicationViewScope;

    private final ApplicationRequestParser requestParser;

    public ComputeApplicationQueryService(ComputeApplicationRepository computeApplicationRepository,
                                          ApplicationSnapshotRepository applicationSnapshotRepository,
                                          ApplicationApprovalRecordRepository applicationApprovalRecordRepository,
                                          ApplicationChangeRepository applicationChangeRepository,
                                          TeamRepository teamRepository,
                                          PermissionService permissionService,
                                          ApplicationViewScope applicationViewScope,
                                          ApplicationRequestParser requestParser) {
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationSnapshotRepository = applicationSnapshotRepository;
        this.applicationApprovalRecordRepository = applicationApprovalRecordRepository;
        this.applicationChangeRepository = applicationChangeRepository;
        this.teamRepository = teamRepository;
        this.permissionService = permissionService;
        this.applicationViewScope = applicationViewScope;
        this.requestParser = requestParser;
    }

    /**
     * 查询调用者有权查看的团队申请。
     *
     * @param teamIdRaw    路径中的团队编号，必须是正整数
     * @param projectIdRaw 可选，按项目筛选，必须是正整数
     * @param statusRaw    可选，按状态筛选，取值为状态名
     * @param page         可选，页码，从 1 开始
     * @param pageSize     可选，单页条数，1 到 100
     * @param accountId    当前登录账号编号，只用于限定范围，不能由请求指定
     * @throws BizException 编号或筛选值非法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      团队不存在返回 {@link ErrorCode#TEAM_NOT_FOUND}；
     *                      没有所属团队身份返回 {@link ErrorCode#APPLICATION_FORBIDDEN}
     */
    public PageResponse<ApplicationListItem> listTeamApplications(String teamIdRaw, String projectIdRaw,
                                                                 String statusRaw, String page, String pageSize,
                                                                 long accountId) {
        long teamId = parsePositiveNumber(teamIdRaw, TEAM_ID_MESSAGE);
        PageQuery pageQuery = PageQuery.of(page, pageSize);
        Long projectFilter = projectIdRaw == null || projectIdRaw.isBlank()
                ? null
                : parsePositiveNumber(projectIdRaw, PROJECT_ID_MESSAGE);
        ComputeApplicationStatus statusFilter = parseStatus(statusRaw);

        if (teamRepository.findById(teamId).isEmpty()) {
            throw new BizException(ErrorCode.TEAM_NOT_FOUND, TEAM_NOT_FOUND_MESSAGE);
        }

        // 负责人范围覆盖全团队；其他人必须是有效成员，且只看到本人提交的申请。
        Long applicantFilter = null;
        if (!permissionService.isTeamOwner(teamId, accountId)) {
            if (!permissionService.isActiveMember(teamId, accountId)) {
                throw new BizException(ErrorCode.APPLICATION_FORBIDDEN, TEAM_SCOPE_REQUIRED_MESSAGE);
            }
            applicantFilter = accountId;
        }

        long totalItems = computeApplicationRepository.countTeamApplications(teamId, projectFilter, statusFilter,
                applicantFilter);
        List<ApplicationListItem> items = computeApplicationRepository
                .findTeamApplications(teamId, projectFilter, statusFilter, applicantFilter,
                        pageQuery.pageSize(), pageQuery.offset())
                .stream()
                .map(this::toListItem)
                .toList();
        return new PageResponse<>(items, pageQuery.page(), pageQuery.pageSize(), totalItems,
                pageQuery.totalPages(totalItems));
    }

    /**
     * 读取调用者有权查看的一笔申请，附带适用快照（修订序号最大的一版）。
     *
     * <p>申请不存在与超出查看范围返回同一结果，调用方无法据响应区分两种情况。
     * 查看范围口径见 {@link ApplicationViewScope}。
     *
     * @param applicationIdRaw 路径中的申请编号；非正整数一律按不可见处理
     * @param accountId        当前登录账号编号，只用于限定范围，不能由请求指定
     * @throws BizException 申请不存在或超出查看范围时返回 {@link ErrorCode#APPLICATION_NOT_FOUND}
     */
    public ApplicationDetail getApplication(String applicationIdRaw, long accountId) {
        long applicationId = requestParser.applicationId(applicationIdRaw);
        ComputeApplication application = computeApplicationRepository.findById(applicationId)
                .orElseThrow(requestParser::applicationNotFound);
        if (!applicationViewScope.canView(application, accountId)) {
            throw requestParser.applicationNotFound();
        }
        ApplicationSnapshot snapshot = applicationSnapshotRepository.findApplicableByApplicationId(applicationId)
                .orElse(null);
        return ApplicationDetail.from(application, snapshot,
                applicationApprovalRecordRepository.findByApplicationId(applicationId),
                applicationChangeRepository.findByApplicationId(applicationId));
    }

    private ApplicationListItem toListItem(ComputeApplication application) {
        return new ApplicationListItem(application.getId(), application.getTeamId(), application.getProjectId(),
                application.getProjectName(), application.getApplicantAccountId(),
                application.getApplicantUsername(), application.getStatus(),
                application.getRequestedAmount(), application.getCurrency(), application.getRecordedAt());
    }

    private long parsePositiveNumber(String raw, String message) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(message);
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(message);
        }
        if (value < 1) {
            throw invalidInput(message);
        }
        return value;
    }

    private ComputeApplicationStatus parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ComputeApplicationStatus.valueOf(raw.trim());
        } catch (IllegalArgumentException e) {
            throw invalidInput(STATUS_MESSAGE);
        }
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }
}
