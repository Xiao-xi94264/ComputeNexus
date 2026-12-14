package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.mapper.ComputeApplicationRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 校验当前会话的团队租借记录查看权限。 */
@Service
public class RentalHistoryAccessService {

    private final CurrentAccountService currentAccountService;
    private final PermissionService permissionService;
    private final ApplicationViewScope applicationViewScope;
    private final ComputeApplicationRepository applicationRepository;

    public RentalHistoryAccessService(CurrentAccountService currentAccountService,
                                      PermissionService permissionService,
                                      ApplicationViewScope applicationViewScope,
                                      ComputeApplicationRepository applicationRepository) {
        this.currentAccountService = currentAccountService;
        this.permissionService = permissionService;
        this.applicationViewScope = applicationViewScope;
        this.applicationRepository = applicationRepository;
    }

    /**
     * 返回列表查询必须使用的申请人筛选条件。负责人返回 {@code null}，表示该团队内不限申请人；
     * 普通成员返回本人账号编号。列表查询始终限定在传入的团队内。
     */
    @Transactional(readOnly = true)
    public Long requireListApplicantFilter(long teamId, HttpServletRequest request) {
        long accountId = requireAccountId(request);
        if (permissionService.isTeamOwner(teamId, accountId)) {
            return null;
        }
        if (permissionService.isActiveMember(teamId, accountId)) {
            return accountId;
        }
        throw new BizException(ErrorCode.TEAM_NOT_FOUND, "团队不存在或不可查看");
    }

    /**
     * 读取路径指定团队中有权查看的算力申请，供团队租借记录详情继续查询。
     */
    @Transactional(readOnly = true)
    public ComputeApplication requireRecord(long teamId, long applicationId, HttpServletRequest request) {
        long accountId = requireAccountId(request);
        return applicationRepository.findById(applicationId)
                .filter(application -> application.getTeamId() == teamId)
                .filter(application -> applicationViewScope.canView(application, accountId))
                .orElseThrow(() -> new BizException(ErrorCode.RENTAL_RECORD_NOT_FOUND, "团队租借记录不存在或不可查看"));
    }

    private long requireAccountId(HttpServletRequest request) {
        return currentAccountService.requireCurrentAccount(request, ErrorCode.RENTAL_HISTORY_AUTH_REQUIRED).getId();
    }
}
