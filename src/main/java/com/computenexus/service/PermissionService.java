package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import com.computenexus.domain.TeamMembership;
import com.computenexus.mapper.TeamMembershipRepository;
import com.computenexus.mapper.TeamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 权限校验服务：管理员、指定团队的团队负责人、指定团队的有效成员。
 * 只回答「某个账号在某个团队内是否具备该身份」，不改变任何数据。
 *
 * 三类身份互相独立：管理员标记不授予任何团队的负责人权限，也不授予成员权限；
 * 团队负责人由 {@code team.owner_account_id} 判定，不要求同时存在成员关系；
 * 成员身份只认状态为 ACTIVE 的团队成员关系。
 */
@Service
public class PermissionService {

    private static final String ADMIN_REQUIRED_MESSAGE = "需要管理员权限";

    private static final String TEAM_OWNER_REQUIRED_MESSAGE = "需要所属团队的负责人权限";

    private static final String TEAM_MEMBER_REQUIRED_MESSAGE = "需要所属团队的有效成员权限";

    private final TeamRepository teamRepository;

    private final TeamMembershipRepository teamMembershipRepository;

    public PermissionService(TeamRepository teamRepository, TeamMembershipRepository teamMembershipRepository) {
        this.teamRepository = teamRepository;
        this.teamMembershipRepository = teamMembershipRepository;
    }

    /**
     * 管理员校验：只看账号上的管理员标记。
     */
    public boolean isAdmin(Account account) {
        return account != null && account.isAdmin();
    }

    /**
     * 指定团队的负责人校验：直接比较该团队记录的负责人账号编号与当前账号编号。
     * 团队不存在、账号未登录或不是该团队负责人时都返回 false。
     */
    @Transactional(readOnly = true)
    public boolean isTeamOwner(Long teamId, Long accountId) {
        if (teamId == null || accountId == null) {
            return false;
        }
        return teamRepository.findById(teamId)
                .map(team -> accountId.equals(team.getOwnerAccountId()))
                .orElse(false);
    }

    /**
     * 指定团队的有效成员校验：只认该团队与账号组合下状态为 ACTIVE 的成员关系。
     */
    @Transactional(readOnly = true)
    public boolean isActiveMember(Long teamId, Long accountId) {
        if (teamId == null || accountId == null) {
            return false;
        }
        return teamMembershipRepository.findByTeamIdAndAccountId(teamId, accountId)
                .filter(TeamMembership::isActive)
                .isPresent();
    }

    /**
     * 需要管理员权限的入口使用。
     */
    public void requireAdmin(Account account) {
        if (!isAdmin(account)) {
            throw new BizException(ErrorCode.FORBIDDEN, ADMIN_REQUIRED_MESSAGE);
        }
    }

    /**
     * 需要指定团队负责人权限的入口使用。管理员身份不豁免本校验。
     */
    @Transactional(readOnly = true)
    public void requireTeamOwner(Long teamId, Long accountId) {
        if (!isTeamOwner(teamId, accountId)) {
            throw new BizException(ErrorCode.FORBIDDEN, TEAM_OWNER_REQUIRED_MESSAGE);
        }
    }

    /**
     * 需要指定团队有效成员权限的入口使用。管理员与团队负责人身份都不豁免本校验。
     */
    @Transactional(readOnly = true)
    public void requireActiveMember(Long teamId, Long accountId) {
        if (!isActiveMember(teamId, accountId)) {
            throw new BizException(ErrorCode.FORBIDDEN, TEAM_MEMBER_REQUIRED_MESSAGE);
        }
    }
}
