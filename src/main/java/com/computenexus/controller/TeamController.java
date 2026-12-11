package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.dto.TeamOwnerCheckResponse;
import com.computenexus.service.TeamMembershipAccessService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 团队接口。当前只提供团队负责人验证入口，用于核对登录身份与所属团队的负责人权限。
 * 身份只来自服务端会话：未登录返回 401，非该团队负责人返回 403。
 *
 * <p>该入口与成员管理操作共用同一门禁
 * {@link TeamMembershipAccessService#requireMemberManager(Long, HttpServletRequest)}，
 * 因此它的 HTTP 结果就是成员管理门禁的判定结果。
 */
@RestController
@RequestMapping("/api/v1/teams")
public class TeamController {

    private final TeamMembershipAccessService teamMembershipAccessService;

    public TeamController(TeamMembershipAccessService teamMembershipAccessService) {
        this.teamMembershipAccessService = teamMembershipAccessService;
    }

    @GetMapping("/{teamId}/owner-check")
    public ResponseEntity<Result<TeamOwnerCheckResponse>> ownerCheck(@PathVariable Long teamId,
                                                                     HttpServletRequest httpRequest) {
        try {
            // 管理员身份不豁免本校验：负责人身份只由指定团队的 owner_account_id 判定。
            teamMembershipAccessService.requireMemberManager(teamId, httpRequest);
            return ResponseEntity.ok(Result.success(new TeamOwnerCheckResponse(teamId)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
