package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.ExpenseConfirmationRequest;
import com.computenexus.dto.ExpenseConfirmationResponse;
import com.computenexus.dto.ExpenseCorrectionRequest;
import com.computenexus.dto.ExpenseCorrectionResponse;
import com.computenexus.dto.ExpenseDetail;
import com.computenexus.dto.ExpenseReturnRequest;
import com.computenexus.dto.ExpenseSubmissionRequest;
import com.computenexus.service.CurrentAccountService;
import com.computenexus.service.ExpenseCorrectionService;
import com.computenexus.service.ExpenseQueryService;
import com.computenexus.service.ExpenseResubmissionService;
import com.computenexus.service.ExpenseReturnService;
import com.computenexus.service.ExpenseSettlementService;
import com.computenexus.service.ExpenseSubmissionService;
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
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerMapping;

/**
 * 费用登记接口：提交、读取与确认。
 *
 * <p>身份只取服务端会话：未登录或会话无效返回 401 / {@code AUTH_REQUIRED}。
 * 可见性沿用算力申请的归属判定：申请人本人与所属团队负责人可读取，其他成员与跨团队身份
 * 按不可见处理。提交还要求调用者是该申请的登记人（申请人本人或接手该申请的负责人），
 * 可见但不是登记人时按无操作权限返回 403 / {@code EXPENSE_FORBIDDEN}。
 * 确认只允许所属团队负责人，复用 {@code ExpenseAccessGuard#requireOwner} 的同一门禁。
 */
@RestController
@RequestMapping("/api/v1")
public class ExpenseController {

    private static final String CORRECTIONS_PATH = "/expenses/{expenseId}/corrections";

    private final CurrentAccountService currentAccountService;

    private final ExpenseQueryService expenseQueryService;

    private final ExpenseSubmissionService expenseSubmissionService;

    private final ExpenseSettlementService expenseSettlementService;

    private final ExpenseReturnService expenseReturnService;

    private final ExpenseResubmissionService expenseResubmissionService;

    private final ExpenseCorrectionService expenseCorrectionService;

    public ExpenseController(CurrentAccountService currentAccountService,
                             ExpenseQueryService expenseQueryService,
                             ExpenseSubmissionService expenseSubmissionService,
                             ExpenseSettlementService expenseSettlementService,
                             ExpenseReturnService expenseReturnService,
                             ExpenseResubmissionService expenseResubmissionService,
                             ExpenseCorrectionService expenseCorrectionService) {
        this.currentAccountService = currentAccountService;
        this.expenseQueryService = expenseQueryService;
        this.expenseSubmissionService = expenseSubmissionService;
        this.expenseSettlementService = expenseSettlementService;
        this.expenseReturnService = expenseReturnService;
        this.expenseResubmissionService = expenseResubmissionService;
        this.expenseCorrectionService = expenseCorrectionService;
    }

    /**
     * 提交费用登记：201 返回费用登记编号、明细、凭证、合计与待费用确认状态（规格第 4 节）。
     * 已批准申请只接受一份登记，重复提交返回 409 {@code EXPENSE_EXISTS}，失败不留半条记录。
     */
    @PostMapping("/applications/{applicationId}/expense")
    public ResponseEntity<Result<ExpenseDetail>> submitExpense(
            @PathVariable("applicationId") String applicationId,
            @RequestBody ExpenseSubmissionRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于写入：未登录时不读取申请或已有登记。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.EXPENSE_AUTH_REQUIRED);
            return ResponseEntity.status(HttpStatus.CREATED).body(Result.success(
                    expenseSubmissionService.submit(applicationId, request, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @GetMapping("/applications/{applicationId}/expense")
    public ResponseEntity<Result<ExpenseDetail>> applicationExpense(
            @PathVariable("applicationId") String applicationId, HttpServletRequest httpRequest) {
        try {
            // 门禁先于查询：未登录时不读取任何费用登记或凭证。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.EXPENSE_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(
                    expenseQueryService.getExpense(applicationId, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 确认费用并同步结算两级预算：200 返回确认金额、释放额度与本次结算的预算流水关联。
     *
     * <p>确认由所属团队负责人办理；同一操作编号重放返回原结果，换编号重复确认返回 409。
     * 缺有效凭证、超出批准额度或状态不允许时整体不写入，登记与申请状态、两级预算与流水保持原值。
     */
    @PostMapping("/expenses/{expenseId}/confirmation")
    public ResponseEntity<Result<ExpenseConfirmationResponse>> confirmExpense(
            @PathVariable("expenseId") String expenseId,
            @RequestBody ExpenseConfirmationRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于读取：未登录时不读取费用登记、费用明细或凭证。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.EXPENSE_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(
                    expenseSettlementService.confirm(expenseId, request, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @PostMapping(CORRECTIONS_PATH)
    public ResponseEntity<Result<ExpenseCorrectionResponse>> correctExpense(
            @PathVariable("expenseId") String expenseId,
            @RequestBody ExpenseCorrectionRequest request,
            HttpServletRequest httpRequest) {
        try {
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.EXPENSE_AUTH_REQUIRED);
            ExpenseCorrectionService.CorrectionResult result = expenseCorrectionService
                    .correct(expenseId, request, account.getId());
            HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
            return ResponseEntity.status(status).body(Result.success(result.response()));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 退回费用：200 返回待修改状态与保留的退回原因（规格第 4 节）。
     *
     * <p>退回由所属团队负责人办理，复用 {@code ExpenseAccessGuard#requireOwner} 的同一门禁。
     * 退回只转登记状态并保留原因：算力申请仍待费用确认，两级预算占用、已确认支出与流水保持原值。
     */
    @PostMapping("/expenses/{expenseId}/return")
    public ResponseEntity<Result<ExpenseDetail>> returnExpense(
            @PathVariable("expenseId") String expenseId,
            @RequestBody ExpenseReturnRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于读取：未登录时不读取费用登记或退回原因。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.EXPENSE_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(
                    expenseReturnService.returnExpense(expenseId, request, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 退回后重提费用：200 返回原登记编号与待费用确认状态（规格第 4 节）。
     *
     * <p>重提人是原申请人或接手该申请的负责人，与提交入口同一登记人口径；明细与凭证整体替换，
     * 退回原因保留。失败整体不写入，登记保持待修改。
     */
    @PutMapping("/expenses/{expenseId}/resubmission")
    public ResponseEntity<Result<ExpenseDetail>> resubmitExpense(
            @PathVariable("expenseId") String expenseId,
            @RequestBody ExpenseSubmissionRequest request,
            HttpServletRequest httpRequest) {
        try {
            // 门禁先于读取：未登录时不读取费用登记或入参以外的状态。
            Account account = currentAccountService.requireCurrentAccount(httpRequest,
                    ErrorCode.EXPENSE_AUTH_REQUIRED);
            return ResponseEntity.ok(Result.success(
                    expenseResubmissionService.resubmit(expenseId, request, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 请求体缺失或不是合法 JSON：参数解析阶段抛出，进不了方法体内的 try/catch，
     * 更正接口按规格返回 422，其他费用入口沿用 400。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> unreadableBody(HttpServletRequest request) {
        boolean correction = ("/api/v1" + CORRECTIONS_PATH)
                .equals(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        ErrorCode code = correction ? ErrorCode.EXPENSE_CORRECTION_INVALID_INPUT : ErrorCode.INVALID_INPUT;
        return failure(new BizException(code, "请求体缺失或格式不合法"));
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
