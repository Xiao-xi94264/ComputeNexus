package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.RecommendationAnswerRequest;
import com.computenexus.dto.RecommendationRequestDetail;
import com.computenexus.dto.RecommendationRequestSubmission;
import com.computenexus.service.CurrentAccountService;
import com.computenexus.service.RecommendationAnswerService;
import com.computenexus.service.RecommendationConstraintChangeService;
import com.computenexus.service.RecommendationRequestQueryService;
import com.computenexus.service.RecommendationRequestSubmissionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 选型需求接口：本人发起、本人查询与本人回答追问。
 *
 * <p>身份只取服务端会话；未登录或会话无效返回 401 / {@code AUTH_REQUIRED}，
 * 编号不存在或不属于当前账号返回 404 / {@code DEMAND_NOT_FOUND}。
 * 管理员身份不扩大范围：查询与回答始终按当前账号限定，没有管理员旁路。
 */
@RestController
@RequestMapping("/api/v1/recommendation-requests")
public class RecommendationRequestController {

    private final CurrentAccountService currentAccountService;

    private final RecommendationRequestSubmissionService recommendationRequestSubmissionService;

    private final RecommendationRequestQueryService recommendationRequestQueryService;

    private final RecommendationAnswerService recommendationAnswerService;

    private final RecommendationConstraintChangeService recommendationConstraintChangeService;

    public RecommendationRequestController(CurrentAccountService currentAccountService,
                                           RecommendationRequestSubmissionService recommendationRequestSubmissionService,
                                           RecommendationRequestQueryService recommendationRequestQueryService,
                                           RecommendationAnswerService recommendationAnswerService,
                                           RecommendationConstraintChangeService recommendationConstraintChangeService) {
        this.currentAccountService = currentAccountService;
        this.recommendationRequestSubmissionService = recommendationRequestSubmissionService;
        this.recommendationRequestQueryService = recommendationRequestQueryService;
        this.recommendationAnswerService = recommendationAnswerService;
        this.recommendationConstraintChangeService = recommendationConstraintChangeService;
    }

    /**
     * 发起选型需求：201 返回需求编号、状态与本次筛选结果（规格第 4 节）。
     */
    @PostMapping
    public ResponseEntity<Result<RecommendationRequestDetail>> submit(
            @RequestBody RecommendationRequestSubmission submission, HttpServletRequest httpRequest) {
        try {
            // 门禁先于写入：未登录时不读取、不保存任何选型需求。
            Account account = currentAccountService.requireCurrentAccount(httpRequest, ErrorCode.DEMAND_AUTH_REQUIRED);
            long requestId = recommendationRequestSubmissionService.submit(submission, account.getId());
            // 与 4-1 的本人回查走同一读取路径，创建后立即按本人范围读回。
            return ResponseEntity.status(HttpStatus.CREATED).body(Result.success(
                    recommendationRequestQueryService.getOwnRequest(Long.toString(requestId), account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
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

    /**
     * 回答一条追问：200 返回更新后的状态与下一条追问或推荐结果（规格第 4 节）。
     */
    @PostMapping("/{requestId}/answers")
    public ResponseEntity<Result<RecommendationRequestDetail>> answer(
            @PathVariable("requestId") String requestId,
            @RequestBody RecommendationAnswerRequest answerRequest, HttpServletRequest httpRequest) {
        try {
            // 门禁先于写入：未登录时不读取、不保存任何回答。
            Account account = currentAccountService.requireCurrentAccount(httpRequest, ErrorCode.DEMAND_AUTH_REQUIRED);
            long id = recommendationAnswerService.accept(requestId, answerRequest, account.getId());
            // 与 4-1 的本人回查走同一读取路径：状态、追问与结果一次读回。
            return ResponseEntity.ok(Result.success(
                    recommendationRequestQueryService.getOwnRequest(Long.toString(id), account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @PostMapping("/{requestId}/constraint-changes")
    public ResponseEntity<Result<RecommendationRequestDetail>> changeConstraints(
            @PathVariable("requestId") String requestId, @RequestBody(required = false) byte[] body,
            HttpServletRequest httpRequest) {
        try {
            Account account = currentAccountService.requireCurrentAccount(httpRequest, ErrorCode.DEMAND_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(
                    recommendationConstraintChangeService.confirm(requestId, body, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 请求体缺失或不是合法 JSON：参数解析阶段抛出，进不了方法体内的 try/catch，
     * 在此按规格第 4 节返回 400 INVALID_INPUT，不用容器默认错误页。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> unreadableBody() {
        return failure(new BizException(ErrorCode.INVALID_INPUT, "请求体缺失或格式不合法"));
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
