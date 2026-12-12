package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.ApplicationDetail;
import com.computenexus.dto.ApplicationListItem;
import com.computenexus.dto.PageResponse;
import com.computenexus.service.ComputeApplicationQueryService;
import com.computenexus.service.CurrentAccountService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 算力申请查询接口。
 *
 * <p>身份只取服务端会话：未登录或会话无效返回 401 / {@code AUTH_REQUIRED}。
 * 查看范围由所属团队身份决定：负责人看所属团队，有效成员只看本人，没有团队身份返回 403 / {@code FORBIDDEN}。
 */
@RestController
@RequestMapping("/api/v1")
public class ApplicationController {

    private final CurrentAccountService currentAccountService;

    private final ComputeApplicationQueryService computeApplicationQueryService;

    public ApplicationController(CurrentAccountService currentAccountService,
                                 ComputeApplicationQueryService computeApplicationQueryService) {
        this.currentAccountService = currentAccountService;
        this.computeApplicationQueryService = computeApplicationQueryService;
    }

    @GetMapping("/teams/{teamId}/applications")
    public ResponseEntity<Result<PageResponse<ApplicationListItem>>> listTeamApplications(
            @PathVariable("teamId") String teamId,
            @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于查询：未登录时不读取任何申请记录。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.APPLICATION_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(computeApplicationQueryService.listTeamApplications(
                    teamId, projectId, status, page, pageSize, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @GetMapping("/applications/{applicationId}")
    public ResponseEntity<Result<ApplicationDetail>> applicationDetail(
            @PathVariable("applicationId") String applicationId, HttpServletRequest httpRequest) {
        try {
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.APPLICATION_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(
                    computeApplicationQueryService.getApplication(applicationId, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
