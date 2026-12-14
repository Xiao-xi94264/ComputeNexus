package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.dto.PageResponse;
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

    @ExceptionHandler(BizException.class)
    ResponseEntity<Result<Void>> failure(BizException exception) {
        return ResponseEntity.status(exception.getErrorCode().getHttpStatus())
                .body(Result.failure(exception.getErrorCode(), exception.getMessage()));
    }
}
