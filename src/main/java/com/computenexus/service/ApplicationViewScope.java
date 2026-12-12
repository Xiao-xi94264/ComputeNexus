package com.computenexus.service;

import com.computenexus.domain.ComputeApplication;
import org.springframework.stereotype.Service;

/**
 * 算力申请与费用登记的查看范围判定，查询入口与审批入口共用同一口径。
 *
 * <p>所属团队负责人可查看本团队任意申请及其费用登记；普通成员只能查看本人提交的申请
 * 及其费用登记。成员关系失效后本人不再享有该团队的成员查看权限，申请由负责人保留查阅，
 * 因此成员身份只认状态为有效的团队成员关系。
 */
@Service
public class ApplicationViewScope {

    private final PermissionService permissionService;

    public ApplicationViewScope(PermissionService permissionService) {
        this.permissionService = permissionService;
    }

    /**
     * 当前账号能否查看这笔申请。负责人身份不要求成员关系；成员身份要求是本人且仍然有效。
     */
    public boolean canView(ComputeApplication application, long accountId) {
        return canView(application.getTeamId(), application.getApplicantAccountId(), accountId);
    }

    /**
     * 同一口径的按归属判定，供只带归属字段的读取结果（如费用登记）复用，避免两处各写一份规则。
     *
     * @param teamId             记录所属团队
     * @param applicantAccountId 记录对应的申请人；为空时成员查看身份不成立
     * @param accountId          当前登录账号编号
     */
    public boolean canView(Long teamId, Long applicantAccountId, long accountId) {
        if (permissionService.isTeamOwner(teamId, accountId)) {
            return true;
        }
        return applicantAccountId != null
                && applicantAccountId == accountId
                && permissionService.isActiveMember(teamId, accountId);
    }
}
