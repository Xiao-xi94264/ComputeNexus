package com.computenexus.dto;

import com.computenexus.domain.TeamMembershipStatus;

/**
 * 直接添加团队成员的成功返回：团队成员关系编号、所属团队、账号与当前状态。
 * 用户名回传库内规范写法，不原样回显请求的大小写。
 */
public class TeamMembershipResponse {

    private final Long id;

    private final Long teamId;

    private final Long accountId;

    private final String username;

    private final TeamMembershipStatus status;

    public TeamMembershipResponse(Long id, Long teamId, Long accountId, String username,
                                  TeamMembershipStatus status) {
        this.id = id;
        this.teamId = teamId;
        this.accountId = accountId;
        this.username = username;
        this.status = status;
    }

    public Long getId() {
        return id;
    }

    public Long getTeamId() {
        return teamId;
    }

    public Long getAccountId() {
        return accountId;
    }

    public String getUsername() {
        return username;
    }

    public TeamMembershipStatus getStatus() {
        return status;
    }
}
