package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.ApplicationCancellationRequest;
import com.computenexus.dto.ApplicationCancellationResponse;
import com.computenexus.dto.ApplicationChangeDecisionRequest;
import com.computenexus.dto.ApplicationChangeDecisionResponse;
import com.computenexus.dto.ApplicationChangeRequest;
import com.computenexus.dto.ApplicationChangeView;
import com.computenexus.dto.ApplicationDecisionRequest;
import com.computenexus.dto.ApplicationDecisionResponse;
import com.computenexus.dto.ApplicationDetail;
import com.computenexus.dto.ApplicationListItem;
import com.computenexus.dto.ApplicationResubmissionRequest;
import com.computenexus.dto.ApplicationSubmissionRequest;
import com.computenexus.dto.PageResponse;
import com.computenexus.service.ApplicationCancellationService;
import com.computenexus.service.ApplicationChangeDecisionService;
import com.computenexus.service.ApplicationChangeService;
import com.computenexus.service.ApplicationDecisionService;
import com.computenexus.service.ApplicationResubmissionService;
import com.computenexus.service.ApplicationSubmissionService;
import com.computenexus.service.ComputeApplicationQueryService;
import com.computenexus.service.CurrentAccountService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 算力申请接口：提交、查询、重提、决策、取消与申请变更。
 *
 * <p>身份只取服务端会话：未登录或会话无效返回 401 / {@code AUTH_REQUIRED}。
 * 提交以当前登录账号为申请人；重提与未批准取消只允许原申请人用原编号办理待修改或
 * 待审批的申请，已批准取消由所属团队负责人确认未租借后办理；
 * 查看范围由所属团队身份决定：负责人看所属团队，有效成员只看本人，没有团队身份返回
 * 403 / {@code FORBIDDEN}。
 *
 * <p>申请变更（方案变更与追加预算审批共用）：提交限申请人或当前经办人，处理限所属团队
 * 负责人，取消另允许提交人本人；一次申请至多一项待审批变更。本票接线追加预算分支。
 */
@RestController
@RequestMapping("/api/v1")
public class ApplicationController {

    private final CurrentAccountService currentAccountService;

    private final ApplicationSubmissionService applicationSubmissionService;

    private final ApplicationResubmissionService applicationResubmissionService;

    private final ComputeApplicationQueryService computeApplicationQueryService;

    private final ApplicationDecisionService applicationDecisionService;

    private final ApplicationCancellationService applicationCancellationService;

    private final ApplicationChangeService applicationChangeService;

    private final ApplicationChangeDecisionService applicationChangeDecisionService;

    public ApplicationController(CurrentAccountService currentAccountService,
                                 ApplicationSubmissionService applicationSubmissionService,
                                 ApplicationResubmissionService applicationResubmissionService,
                                 ComputeApplicationQueryService computeApplicationQueryService,
                                 ApplicationDecisionService applicationDecisionService,
                                 ApplicationCancellationService applicationCancellationService,
                                 ApplicationChangeService applicationChangeService,
                                 ApplicationChangeDecisionService applicationChangeDecisionService) {
        this.currentAccountService = currentAccountService;
        this.applicationSubmissionService = applicationSubmissionService;
        this.applicationResubmissionService = applicationResubmissionService;
        this.computeApplicationQueryService = computeApplicationQueryService;
        this.applicationDecisionService = applicationDecisionService;
        this.applicationCancellationService = applicationCancellationService;
        this.applicationChangeService = applicationChangeService;
        this.applicationChangeDecisionService = applicationChangeDecisionService;
    }

    /**
     * 提交算力申请：201 返回待审批申请与方案和报价快照；业务失败保持原状，无部分写入。
     */
    @PostMapping("/teams/{teamId}/applications")
    public ResponseEntity<Result<ApplicationDetail>> submitApplication(
            @PathVariable("teamId") String teamId,
            @RequestBody ApplicationSubmissionRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于写入：未登录时不读取任何输入以外的状态。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.APPLICATION_AUTH_REQUIRED);
            ApplicationDetail detail = applicationSubmissionService.submit(teamId, request, account.getId());
            return ResponseEntity.status(HttpStatus.CREATED).body(Result.success(detail));
        } catch (BizException e) {
            return failure(e);
        }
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

    /**
     * 算力申请重提：退回后由原申请人用原编号提交更新后的方案、租用时长与申请金额，
     * 200 返回回到待审批的申请与新一版快照（规格第 4 节）。仅待修改可重提，失败不改变状态或预算。
     */
    @PutMapping("/applications/{applicationId}/resubmission")
    public ResponseEntity<Result<ApplicationDetail>> resubmitApplication(
            @PathVariable("applicationId") String applicationId,
            @RequestBody ApplicationResubmissionRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于写入：未登录时不读取任何输入以外的状态。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.APPLICATION_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(
                    applicationResubmissionService.resubmit(applicationId, request, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 算力申请决策：批准、退回、拒绝共用同一入口，返回处理后的申请、
     * 审批记录与批准金额（规格第 4 节）。失败不改变状态或预算。
     */
    @PostMapping("/applications/{applicationId}/decisions")
    public ResponseEntity<Result<ApplicationDecisionResponse>> decideApplication(
            @PathVariable("applicationId") String applicationId,
            @RequestBody ApplicationDecisionRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于写入：未登录时不读取任何输入以外的状态。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.APPLICATION_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(
                    applicationDecisionService.decide(applicationId, request, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 算力申请取消：原申请人取消本人待审批或待修改的申请，或所属团队负责人确认未租借后
     * 取消已批准申请，200 返回已取消的申请、取消记录与释放金额（规格第 4 节）。
     * 未批准申请原先没有占用，释放金额为零；已批准申请同额释放两级占用。
     * 已发生租借返回 409 {@code RENTAL_ALREADY_OCCURRED}，失败不改变状态、预算或记录。
     */
    @PostMapping("/applications/{applicationId}/cancellation")
    public ResponseEntity<Result<ApplicationCancellationResponse>> cancelApplication(
            @PathVariable("applicationId") String applicationId,
            @RequestBody ApplicationCancellationRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于写入：未登录时不读取任何输入以外的状态。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.APPLICATION_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(
                    applicationCancellationService.cancel(applicationId, request, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 申请变更提交：已批准或待费用确认的申请按追加预算提出一项待审批变更，
     * 201 返回变更编号与待审批状态（规格第 4 节）。同一申请已有待审批变更返回
     * 409 {@code CHANGE_PENDING}，失败不落库。
     */
    @PostMapping("/applications/{applicationId}/changes")
    public ResponseEntity<Result<ApplicationChangeView>> submitApplicationChange(
            @PathVariable("applicationId") String applicationId,
            @RequestBody ApplicationChangeRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于写入：未登录时不读取任何申请或已有变更。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.APPLICATION_AUTH_REQUIRED);
            return ResponseEntity.status(HttpStatus.CREATED).body(Result.success(
                    applicationChangeService.submit(applicationId, request, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 申请变更决策：批准、拒绝或取消一项待审批变更，200 返回处理后的变更状态、批准额度与
     * 适用快照（规格第 4 节）。批准只对追加差额增加批准金额与两级占用；拒绝与取消保持
     * 原批准额度、原占用与原申请状态，失败不改变任何记录。
     */
    @PostMapping("/applications/{applicationId}/changes/{changeId}/decisions")
    public ResponseEntity<Result<ApplicationChangeDecisionResponse>> decideApplicationChange(
            @PathVariable("applicationId") String applicationId,
            @PathVariable("changeId") String changeId,
            @RequestBody ApplicationChangeDecisionRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于写入：未登录时不读取任何申请或变更。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.APPLICATION_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(applicationChangeDecisionService.decide(
                    applicationId, changeId, request, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 请求体缺失或不是合法 JSON：参数解析阶段抛出，进不了方法体内的 try/catch，
     * 在此按规格第 4 节返回 422 INVALID_INPUT，不用容器默认错误页。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> unreadableBody() {
        return failure(new BizException(ErrorCode.APPLICATION_INVALID_INPUT, "请求体缺失或格式不合法"));
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
