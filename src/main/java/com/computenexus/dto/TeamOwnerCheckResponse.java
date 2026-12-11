package com.computenexus.dto;

/**
 * 团队负责人验证入口的成功返回：只回传被验证的团队编号。
 */
public class TeamOwnerCheckResponse {

    private final Long teamId;

    public TeamOwnerCheckResponse(Long teamId) {
        this.teamId = teamId;
    }

    public Long getTeamId() {
        return teamId;
    }
}
