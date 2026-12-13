package com.computenexus.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;

/**
 * 团队成员关系（Spring Data JDBC 实体）。
 * 表示用户与团队之间用于判断当前成员身份及状态的关系；同一团队与账号组合唯一。
 * 团队负责人身份记录在 {@code team.owner_account_id}，不要求同时存在一条成员关系。
 */
public class TeamMembership {

    @Id
    private Long id;

    private Long teamId;

    private Long accountId;

    private TeamMembershipStatus status;

    /** 展示用：账号用户名，成员列表查询时联表取得，不是本表的列。 */
    @Transient
    private String username;

    public TeamMembership() {
    }

    public TeamMembership(Long teamId, Long accountId, TeamMembershipStatus status) {
        this.teamId = teamId;
        this.accountId = accountId;
        this.status = status;
    }

    /**
     * 是否为有效成员：只有 ACTIVE 状态享有所属团队的成员权限。
     */
    public boolean isActive() {
        return status == TeamMembershipStatus.ACTIVE;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getTeamId() {
        return teamId;
    }

    public void setTeamId(Long teamId) {
        this.teamId = teamId;
    }

    public Long getAccountId() {
        return accountId;
    }

    public void setAccountId(Long accountId) {
        this.accountId = accountId;
    }

    public TeamMembershipStatus getStatus() {
        return status;
    }

    public void setStatus(TeamMembershipStatus status) {
        this.status = status;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }
}
