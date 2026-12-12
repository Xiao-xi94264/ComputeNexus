package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.ProjectBudgetUpdateRequest;
import com.computenexus.dto.ProjectBudgetView;
import com.computenexus.dto.TeamBudgetUpdateRequest;
import com.computenexus.dto.TeamBudgetView;
import com.computenexus.service.CurrentAccountService;
import com.computenexus.service.ProjectBudgetService;
import com.computenexus.service.TeamBudgetConfigurationService;
import com.computenexus.service.TeamBudgetQueryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 团队预算与项目预算入口。身份只取服务端会话：未登录 401 AUTH_REQUIRED；
 * 无查看范围 404 TEAM_NOT_FOUND；尚未配置预算 404 BUDGET_NOT_FOUND；项目不在该团队 404 PROJECT_NOT_FOUND。
 * 配置团队额度只允许所属团队负责人，新额度低于已用额度 409 BUDGET_LIMIT_TOO_LOW，
 * 改写已固定币种 409 CURRENCY_MISMATCH。项目上限的读取与配置同样只允许所属团队负责人，
 * 新上限低于该项目已用额度 409 BUDGET_LIMIT_TOO_LOW。
 */
@RestController
@RequestMapping("/api/v1/teams")
public class TeamBudgetController {

    private final CurrentAccountService currentAccountService;

    private final TeamBudgetQueryService teamBudgetQueryService;

    private final TeamBudgetConfigurationService teamBudgetConfigurationService;

    private final ProjectBudgetService projectBudgetService;

    public TeamBudgetController(CurrentAccountService currentAccountService,
                                TeamBudgetQueryService teamBudgetQueryService,
                                TeamBudgetConfigurationService teamBudgetConfigurationService,
                                ProjectBudgetService projectBudgetService) {
        this.currentAccountService = currentAccountService;
        this.teamBudgetQueryService = teamBudgetQueryService;
        this.teamBudgetConfigurationService = teamBudgetConfigurationService;
        this.projectBudgetService = projectBudgetService;
    }

    @GetMapping("/{teamId}/budget")
    public ResponseEntity<Result<TeamBudgetView>> readBudget(@PathVariable Long teamId,
                                                             HttpServletRequest request) {
        try {
            Account currentAccount = currentAccountService.requireCurrentAccount(request);
            return ResponseEntity.ok(Result.success(teamBudgetQueryService.readBudget(teamId, currentAccount)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @PutMapping("/{teamId}/budget")
    public ResponseEntity<Result<TeamBudgetView>> configureBudget(@PathVariable Long teamId,
                                                                  @RequestBody TeamBudgetUpdateRequest body,
                                                                  HttpServletRequest request) {
        try {
            Account currentAccount = currentAccountService.requireCurrentAccount(request);
            return ResponseEntity.ok(Result.success(
                    teamBudgetConfigurationService.configureBudget(teamId, currentAccount, body)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @GetMapping("/{teamId}/projects/{projectId}/budget")
    public ResponseEntity<Result<ProjectBudgetView>> readProjectBudget(@PathVariable Long teamId,
                                                                       @PathVariable Long projectId,
                                                                       HttpServletRequest request) {
        try {
            Account currentAccount = currentAccountService.requireCurrentAccount(request);
            return ResponseEntity.ok(Result.success(
                    projectBudgetService.readProjectBudget(teamId, projectId, currentAccount)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @PutMapping("/{teamId}/projects/{projectId}/budget")
    public ResponseEntity<Result<ProjectBudgetView>> configureProjectLimit(@PathVariable Long teamId,
                                                                           @PathVariable Long projectId,
                                                                           @RequestBody ProjectBudgetUpdateRequest body,
                                                                           HttpServletRequest request) {
        try {
            Account currentAccount = currentAccountService.requireCurrentAccount(request);
            return ResponseEntity.ok(Result.success(
                    projectBudgetService.configureLimit(teamId, projectId, currentAccount, body)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        ErrorCode errorCode = e.getErrorCode() == ErrorCode.UNAUTHORIZED
                ? ErrorCode.BUDGET_AUTH_REQUIRED
                : e.getErrorCode();
        HttpStatus status = HttpStatus.valueOf(errorCode.getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(errorCode, e.getMessage()));
    }
}
