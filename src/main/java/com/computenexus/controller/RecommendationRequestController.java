package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.RecommendationRequestDetail;
import com.computenexus.service.CurrentAccountService;
import com.computenexus.service.RecommendationRequestQueryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 选型需求本人查询接口。
 *
 * <p>身份只取服务端会话；未登录或会话无效返回 401 / {@code AUTH_REQUIRED}，
 * 编号不存在或不属于当前账号返回 404 / {@code DEMAND_NOT_FOUND}。
 * 管理员身份不扩大范围：查询始终按当前账号限定，没有管理员旁路。
 */
@RestController
@RequestMapping("/api/v1/recommendation-requests")
public class RecommendationRequestController {

    private final CurrentAccountService currentAccountService;

    private final RecommendationRequestQueryService recommendationRequestQueryService;

    public RecommendationRequestController(CurrentAccountService currentAccountService,
                                           RecommendationRequestQueryService recommendationRequestQueryService) {
        this.currentAccountService = currentAccountService;
        this.recommendationRequestQueryService = recommendationRequestQueryService;
    }

    @GetMapping("/{requestId}")
    public ResponseEntity<Result<RecommendationRequestDetail>> detail(
            @PathVariable("requestId") String requestId, HttpServletRequest httpRequest) {
        try {
            // 门禁先于查询：未登录时不读取任何需求记录。
            Account account = currentAccountService.requireCurrentAccount(httpRequest, ErrorCode.DEMAND_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(
                    recommendationRequestQueryService.getOwnRequest(requestId, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
