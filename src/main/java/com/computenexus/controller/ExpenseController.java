package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.ExpenseDetail;
import com.computenexus.dto.ExpenseSubmissionRequest;
import com.computenexus.service.CurrentAccountService;
import com.computenexus.service.ExpenseQueryService;
import com.computenexus.service.ExpenseSubmissionService;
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
 * 费用登记接口：提交与读取。
 *
 * <p>身份只取服务端会话：未登录或会话无效返回 401 / {@code AUTH_REQUIRED}。
 * 可见性沿用算力申请的归属判定：申请人本人与所属团队负责人可读取，其他成员与跨团队身份
 * 按不可见处理。提交还要求调用者是该申请的登记人（申请人本人或接手该申请的负责人），
 * 可见但不是登记人时按无操作权限返回 403 / {@code EXPENSE_FORBIDDEN}。
 */
@RestController
@RequestMapping("/api/v1")
public class ExpenseController {

    private final CurrentAccountService currentAccountService;

    private final ExpenseQueryService expenseQueryService;

    private final ExpenseSubmissionService expenseSubmissionService;

    public ExpenseController(CurrentAccountService currentAccountService,
                             ExpenseQueryService expenseQueryService,
                             ExpenseSubmissionService expenseSubmissionService) {
        this.currentAccountService = currentAccountService;
        this.expenseQueryService = expenseQueryService;
        this.expenseSubmissionService = expenseSubmissionService;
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
     * 请求体缺失或不是合法 JSON：参数解析阶段抛出，进不了方法体内的 try/catch，
     * 在此按输入类失败返回 400 {@code INVALID_INPUT}，不用容器默认错误页。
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
