package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.mapper.ComputeApplicationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 算力申请的审批权限门禁，供随后的批准、退回、拒绝、取消与申请变更入口复用。
 *
 * <p>判定顺序与查询入口一致：先按查看范围判定可见性，申请不存在与不可见返回同一结果；
 * 可见后再要求调用者是所属团队负责人，普通成员因此得到拒绝。
 * 管理员标记本身不放行；管理员若恰好是所属团队负责人，则按负责人身份通过。
 *
 * <p>本票只提供校验，不改变任何数据：审批动作与预算占用由随后的票实现。
 */
@Service
public class ApplicationApprovalAccessService {

    private static final String APPLICATION_NOT_FOUND_MESSAGE = "算力申请不存在";

    private static final String TEAM_OWNER_REQUIRED_MESSAGE = "需要所属团队的负责人权限";

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationViewScope applicationViewScope;

    private final PermissionService permissionService;

    public ApplicationApprovalAccessService(ComputeApplicationRepository computeApplicationRepository,
                                            ApplicationViewScope applicationViewScope,
                                            PermissionService permissionService) {
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationViewScope = applicationViewScope;
        this.permissionService = permissionService;
    }

    /**
     * 校验调用者是否有权审批指定申请。
     *
     * @param applicationId 算力申请编号
     * @param accountId     当前登录账号编号，只来自会话
     * @return 通过校验的申请，供审批入口在同一流程内继续使用
     * @throws BizException 申请不存在或超出查看范围返回 {@link ErrorCode#APPLICATION_NOT_FOUND}；
     *                      可见但调用者不是所属团队负责人返回 {@link ErrorCode#APPLICATION_FORBIDDEN}
     */
    @Transactional(readOnly = true)
    public ComputeApplication requireApprover(long applicationId, long accountId) {
        ComputeApplication application = computeApplicationRepository.findById(applicationId)
                .orElseThrow(this::applicationNotFound);
        if (!applicationViewScope.canView(application, accountId)) {
            throw applicationNotFound();
        }
        if (!permissionService.isTeamOwner(application.getTeamId(), accountId)) {
            throw new BizException(ErrorCode.APPLICATION_FORBIDDEN, TEAM_OWNER_REQUIRED_MESSAGE);
        }
        return application;
    }

    private BizException applicationNotFound() {
        return new BizException(ErrorCode.APPLICATION_NOT_FOUND, APPLICATION_NOT_FOUND_MESSAGE);
    }
}
