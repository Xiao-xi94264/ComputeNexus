package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.dto.PageResponse;
import com.computenexus.dto.RentalHistoryDetail;
import com.computenexus.dto.RentalHistoryListItem;
import com.computenexus.service.RentalHistoryQueryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 团队租借记录接口：列表与单笔详情，均为只读。
 *
 * <p>身份与查看范围只取服务端会话：未登录返回 401 {@code AUTH_REQUIRED}；路径团队、记录归属或
 * 当前账号权限任一不成立返回 404 {@code RENTAL_RECORD_NOT_FOUND}。查询不产生团队订单、
 * 第三方订单、额外占用或支付（规格第 2 节）。
 */
@RestController
@RequestMapping("/api/v1/teams/{teamId}/rental-history")
public class RentalHistoryController {

    private final RentalHistoryQueryService queryService;

    public RentalHistoryController(RentalHistoryQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping
    public Result<PageResponse<RentalHistoryListItem>> list(
            @PathVariable String teamId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String applicantAccountId,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            HttpServletRequest request) {
        return Result.success(queryService.list(teamId, status, projectId, applicantAccountId, page, pageSize, request));
    }

    @GetMapping("/{applicationId}")
    public Result<RentalHistoryDetail> detail(
            @PathVariable String teamId,
            @PathVariable String applicationId,
            HttpServletRequest request) {
        return Result.success(queryService.detail(teamId, applicationId, request));
    }

    @ExceptionHandler(BizException.class)
    ResponseEntity<Result<Void>> failure(BizException exception) {
        return ResponseEntity.status(exception.getErrorCode().getHttpStatus())
                .body(Result.failure(exception.getErrorCode(), exception.getMessage()));
    }
}
