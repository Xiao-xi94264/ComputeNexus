package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 团队预算访问门禁，供读取、维护和完整流水入口复用。
 *
 * <p>读取范围：所属团队负责人或状态为 ACTIVE 的有效成员；两者都不满足时统一返回
 * {@code 404 TEAM_NOT_FOUND}，不区分「团队不存在」与「无查看范围」，避免探测团队。
 * 维护额度与读取完整预算流水只允许所属团队负责人：可见但不是负责人返回 403。
 *
 * <p>平台管理员标记不参与任何团队预算判定；管理员以本人账号加入团队后，
 * 也只能按成员或负责人身份取得对应权限。
 */
@Service
public class TeamBudgetAccessGuard {

    public enum BudgetScope {
        OWNER,
        MEMBER
    }

    private static final String TEAM_NOT_VISIBLE_MESSAGE = "团队不存在或当前账号不在该团队的预算查看范围内";

    private static final String MAINTENANCE_FORBIDDEN_MESSAGE = "只有所属团队负责人可以修改团队预算";

    private static final String LEDGER_FORBIDDEN_MESSAGE = "只有所属团队负责人可以读取完整预算流水";

    private static final String PROJECT_BUDGET_FORBIDDEN_MESSAGE = "只有所属团队负责人可以查看或配置项目预算";

    private final PermissionService permissionService;

    public TeamBudgetAccessGuard(PermissionService permissionService) {
        this.permissionService = permissionService;
    }

    /**
     * 读取范围判定：负责人优先于成员，返回本次请求可使用的预算视图范围。
     */
    @Transactional(readOnly = true)
    public BudgetScope requireReadAccess(Long teamId, Account account) {
        Long accountId = account.getId();
        if (permissionService.isTeamOwner(teamId, accountId)) {
            return BudgetScope.OWNER;
        }
        if (permissionService.isActiveMember(teamId, accountId)) {
            return BudgetScope.MEMBER;
        }
        throw new BizException(ErrorCode.TEAM_NOT_FOUND, TEAM_NOT_VISIBLE_MESSAGE);
    }

    /**
     * 维护门禁：修改团队额度只允许所属团队负责人。
     */
    @Transactional(readOnly = true)
    public void requireMaintenanceAccess(Long teamId, Account account) {
        requireOwnerScope(teamId, account, MAINTENANCE_FORBIDDEN_MESSAGE);
    }

    /**
     * 完整流水门禁：读取团队全部预算流水只允许所属团队负责人。
     */
    @Transactional(readOnly = true)
    public void requireLedgerAccess(Long teamId, Account account) {
        requireOwnerScope(teamId, account, LEDGER_FORBIDDEN_MESSAGE);
    }

    /**
     * 项目预算门禁：项目上限的读取与配置都只允许所属团队负责人。
     *
     * <p>先按团队范围判定：不是成员也不是负责人返回 {@code 404 TEAM_NOT_FOUND}；
     * 在团队范围内但不是负责人返回 {@code 403 FORBIDDEN}。项目归属由调用方在通过本门禁后校验。
     */
    @Transactional(readOnly = true)
    public void requireProjectBudgetAccess(Long teamId, Account account) {
        requireOwnerScope(teamId, account, PROJECT_BUDGET_FORBIDDEN_MESSAGE);
    }

    private void requireOwnerScope(Long teamId, Account account, String forbiddenMessage) {
        if (requireReadAccess(teamId, account) != BudgetScope.OWNER) {
            throw new BizException(ErrorCode.BUDGET_FORBIDDEN, forbiddenMessage);
        }
    }
}
