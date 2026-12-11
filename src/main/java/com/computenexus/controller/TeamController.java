package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.TeamOwnerCheckResponse;
import com.computenexus.service.CurrentAccountService;
import com.computenexus.service.PermissionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 团队接口。当前只提供本票验收用的团队负责人验证入口。
 * 身份只来自服务端会话：未登录返回 401，非所属团队负责人返回 403。
 */
@RestController
@RequestMapping("/api/v1/teams")
public class TeamController {

    private final CurrentAccountService currentAccountService;

    private final PermissionService permissionService;

    public TeamController(CurrentAccountService currentAccountService, PermissionService permissionService) {
        this.currentAccountService = currentAccountService;
        this.permissionService = permissionService;
    }

    @GetMapping("/{teamId}/owner-check")
    public ResponseEntity<Result<TeamOwnerCheckResponse>> ownerCheck(@PathVariable Long teamId,
                                                                     HttpServletRequest httpRequest) {
        try {
            Account currentAccount = currentAccountService.requireCurrentAccount(httpRequest);
            // 管理员身份不豁免本校验：负责人身份只由指定团队的 owner_account_id 判定。
            permissionService.requireTeamOwner(teamId, currentAccount.getId());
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
