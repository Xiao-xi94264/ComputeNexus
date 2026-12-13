package com.computenexus.service;

import com.computenexus.domain.ComputeApplication;
import org.springframework.stereotype.Service;

/**
 * 费用登记人的判定，供费用提交（02 票）与退回后重提（03 票）共用同一口径。
 *
 * <p>登记人按规格第 1、2 节：申请人本人（仍是有效成员），或接手了该申请的所属团队负责人。
 * 接手以申请的经办人为准，经办人只在成员关系失效时被改写为负责人（ADR 0004），
 * 因此仍在职成员的申请由其本人登记或重提，负责人不能代办。
 */
@Service
public class ExpenseRegistrarGuard {

    private final PermissionService permissionService;

    public ExpenseRegistrarGuard(PermissionService permissionService) {
        this.permissionService = permissionService;
    }

    /**
     * 调用者是否是这笔申请的登记人：申请人本人且成员关系仍有效，或接手该申请的所属团队负责人。
     *
     * <p>经办人只在成员关系失效时被改写为负责人（ADR 0004），因此「经办人是负责人」即已接手；
     * 仍在职成员的申请经办人是成员本人，负责人不能代为登记或重提（规格第 1、2 节）。
     */
    public boolean isRegistrar(ComputeApplication application, long accountId) {
        Long teamId = application.getTeamId();
        if (application.getApplicantAccountId() != null
                && application.getApplicantAccountId() == accountId
                && permissionService.isActiveMember(teamId, accountId)) {
            return true;
        }
        return application.getHandlerAccountId() != null
                && application.getHandlerAccountId() == accountId
                && permissionService.isTeamOwner(teamId, accountId);
    }
}
