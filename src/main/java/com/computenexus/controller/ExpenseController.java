package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.ExpenseDetail;
import com.computenexus.service.CurrentAccountService;
import com.computenexus.service.ExpenseQueryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 费用登记读取接口。
 *
 * <p>身份只取服务端会话：未登录或会话无效返回 401 / {@code AUTH_REQUIRED}。
 * 读取范围沿用算力申请的归属判定：申请人与所属团队负责人可读取费用登记与凭证，
 * 其他成员与跨团队身份，以及尚无费用登记的申请，一律返回 404 / {@code EXPENSE_NOT_FOUND}。
 */
@RestController
@RequestMapping("/api/v1")
public class ExpenseController {

    private final CurrentAccountService currentAccountService;

    private final ExpenseQueryService expenseQueryService;

    public ExpenseController(CurrentAccountService currentAccountService, ExpenseQueryService expenseQueryService) {
        this.currentAccountService = currentAccountService;
        this.expenseQueryService = expenseQueryService;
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

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
