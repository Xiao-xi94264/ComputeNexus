package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.dto.AddMemberRequest;
import com.computenexus.dto.TeamMembershipResponse;
import com.computenexus.dto.TeamOwnerCheckResponse;
import com.computenexus.service.MemberAdditionResult;
import com.computenexus.service.TeamMembershipAccessService;
import com.computenexus.service.TeamMembershipService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 团队接口：团队负责人验证入口，以及负责人按唯一用户名直接添加成员。
 * 身份只来自服务端会话：未登录返回 401，非该团队负责人返回 403。
 */
@RestController
@RequestMapping("/api/v1/teams")
public class TeamController {

    private final TeamMembershipAccessService teamMembershipAccessService;

    private final TeamMembershipService teamMembershipService;

    public TeamController(TeamMembershipAccessService teamMembershipAccessService,
                          TeamMembershipService teamMembershipService) {
        this.teamMembershipAccessService = teamMembershipAccessService;
        this.teamMembershipService = teamMembershipService;
    }

    @GetMapping("/{teamId}/owner-check")
    public ResponseEntity<Result<TeamOwnerCheckResponse>> ownerCheck(@PathVariable Long teamId,
                                                                     HttpServletRequest httpRequest) {
        try {
            // 与成员管理操作共用入口：管理员身份不豁免本校验，负责人身份只由目标团队的 owner_account_id 判定。
            teamMembershipAccessService.requireMemberManagementOwner(teamId, httpRequest);
            return ResponseEntity.ok(Result.success(new TeamOwnerCheckResponse(teamId)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 直接添加成员：先校验当前账号是目标团队负责人，再按用户名定位已注册账号。
     * 新建关系返回 201，重复添加已有效成员幂等返回 200 与既有关系。
     */
    @PostMapping("/{teamId}/members")
    public ResponseEntity<Result<TeamMembershipResponse>> addMember(
            @PathVariable Long teamId,
            @RequestBody(required = false) AddMemberRequest requestBody,
            HttpServletRequest httpRequest) {
        try {
            teamMembershipAccessService.requireMemberManagementOwner(teamId, httpRequest);
            String username = requestBody == null ? null : requestBody.getUsername();
            MemberAdditionResult addition = teamMembershipService.addMember(teamId, username);
            TeamMembershipResponse response = new TeamMembershipResponse(
                    addition.membership().getId(),
                    addition.membership().getTeamId(),
                    addition.membership().getAccountId(),
                    addition.username(),
                    addition.membership().getStatus());
            HttpStatus status = addition.created() ? HttpStatus.CREATED : HttpStatus.OK;
            return ResponseEntity.status(status).body(Result.success(response));
        } catch (BizException e) {
            return failure(e);
        }
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
