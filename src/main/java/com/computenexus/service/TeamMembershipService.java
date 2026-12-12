package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import com.computenexus.domain.TeamMembership;
import com.computenexus.domain.TeamMembershipStatus;
import com.computenexus.mapper.AccountRepository;
import com.computenexus.mapper.TeamMembershipRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * 团队成员关系的写入口：负责人按唯一用户名直接添加已注册账号。
 *
 * <p>用户名查找沿用账号注册时的判重口径（不区分大小写、首尾空格去除），不新建账号。
 * 同一团队与账号组合由数据库唯一约束保证至多一条关系：
 * <ul>
 *   <li>已有 ACTIVE 关系：幂等命中，返回既有关系，不新增记录；</li>
 *   <li>已有失效关系（LEFT / REMOVED / ACCOUNT_DISABLED）：拒绝，保持原状态；
 *       失效关系只通过新的团队邀请恢复，直接添加不改变它；</li>
 *   <li>无关系：新建一条 ACTIVE 关系。</li>
 * </ul>
 *
 * <p>权限校验不在这里重复实现：调用方必须先经过
 * {@link TeamMembershipAccessService#requireMemberManagementOwner}。
 */
@Service
public class TeamMembershipService {

    private static final String USERNAME_REQUIRED_MESSAGE = "用户名不能为空";

    private static final String USER_NOT_FOUND_MESSAGE = "用户名不存在";

    private static final String INACTIVE_MEMBERSHIP_MESSAGE = "该账号在此团队已有失效的成员关系，不能直接添加";

    private static final String CONCURRENT_ADDITION_MESSAGE = "该账号已是团队成员，请重试";

    private final AccountRepository accountRepository;

    private final TeamMembershipRepository teamMembershipRepository;

    public TeamMembershipService(AccountRepository accountRepository,
                                 TeamMembershipRepository teamMembershipRepository) {
        this.accountRepository = accountRepository;
        this.teamMembershipRepository = teamMembershipRepository;
    }

    /**
     * 按唯一用户名把已注册账号直接加入指定团队。
     *
     * @param teamId   目标团队编号，调用方已确认当前账号是该团队负责人
     * @param username 请求给出的用户名，允许首尾空格，不区分大小写
     * @return 当前有效的成员关系，以及本次是否新建
     * @throws BizException 用户名为空 400；用户名不存在 404；已有失效关系 409
     */
    @Transactional
    public MemberAdditionResult addMember(Long teamId, String username) {
        String target = trimToNull(username);
        if (target == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, USERNAME_REQUIRED_MESSAGE);
        }

        Account account = accountRepository.findByUsernameIgnoreCase(target)
                .orElseThrow(() -> new BizException(ErrorCode.USER_NOT_FOUND, USER_NOT_FOUND_MESSAGE));

        Optional<TeamMembership> existing =
                teamMembershipRepository.findByTeamIdAndAccountId(teamId, account.getId());
        if (existing.isPresent()) {
            return existingMembershipOrReject(account, existing.get());
        }

        try {
            TeamMembership saved = teamMembershipRepository.save(
                    new TeamMembership(teamId, account.getId(), TeamMembershipStatus.ACTIVE));
            return new MemberAdditionResult(saved, account.getUsername(), true);
        } catch (DuplicateKeyException ignored) {
            // 并发添加同一账号：组合唯一约束兜底，回到既有关系判定，不产生第二条记录。
            // 若并发事务尚未提交、当前读不到该行，按冲突返回，避免把持久层异常直接漏成无错误码的 500。
            TeamMembership raced = teamMembershipRepository.findByTeamIdAndAccountId(teamId, account.getId())
                    .orElseThrow(() -> new BizException(ErrorCode.CONFLICT, CONCURRENT_ADDITION_MESSAGE));
            return existingMembershipOrReject(account, raced);
        }
    }

    private MemberAdditionResult existingMembershipOrReject(Account account, TeamMembership existing) {
        if (existing.isActive()) {
            return new MemberAdditionResult(existing, account.getUsername(), false);
        }
        throw new BizException(ErrorCode.CONFLICT, INACTIVE_MEMBERSHIP_MESSAGE);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
