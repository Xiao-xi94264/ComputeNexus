package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.AccountResponse;
import com.computenexus.dto.LoginRequest;
import com.computenexus.dto.RegisterRequest;
import com.computenexus.service.AccountService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Optional;

/**
 * 认证接口。注册成功返回 201，登录成功返回 200，业务异常在 controller 内捕获转为统一返回体。
 * 登录态只由服务端 Servlet 会话承载，会话中仅保存账号编号。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    /** 会话中保存账号编号的属性名。 */
    public static final String SESSION_ACCOUNT_ID = "computenexus.accountId";

    private static final String SESSION_REQUIRED_MESSAGE = "未登录或会话已失效";

    private final AccountService accountService;

    public AuthController(AccountService accountService) {
        this.accountService = accountService;
    }

    @PostMapping("/register")
    public ResponseEntity<Result<AccountResponse>> register(@RequestBody RegisterRequest request) {
        try {
            Account account = accountService.register(request);
            return ResponseEntity.status(HttpStatus.CREATED).body(Result.success(publicAccount(account)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @PostMapping("/login")
    public ResponseEntity<Result<AccountResponse>> login(@RequestBody(required = false) LoginRequest request,
                                                         HttpServletRequest httpRequest) {
        try {
            Account account = accountService.authenticate(request);
            // 只有密码校验通过后才建立登录态。
            establishSession(httpRequest, account.getId());
            return ResponseEntity.ok(Result.success(publicAccount(account)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    @GetMapping("/me")
    public ResponseEntity<Result<AccountResponse>> me(HttpServletRequest httpRequest) {
        // 身份只从服务端会话读取，不接受请求参数或请求头自带身份。
        HttpSession session = httpRequest.getSession(false);
        Object accountId = session == null ? null : session.getAttribute(SESSION_ACCOUNT_ID);
        if (!(accountId instanceof Long id)) {
            return unauthorized();
        }

        Optional<Account> account = accountService.findById(id);
        if (account.isEmpty()) {
            // 会话指向的账号已不存在，按未登录处理并清掉会话身份。
            session.invalidate();
            return unauthorized();
        }
        return ResponseEntity.ok(Result.success(publicAccount(account.get())));
    }

    /**
     * 建立登录态：无会话时新建，已有会话时更换会话 ID 以防御会话固定攻击。
     */
    private void establishSession(HttpServletRequest httpRequest, Long accountId) {
        HttpSession session = httpRequest.getSession(false);
        if (session == null) {
            session = httpRequest.getSession(true);
        } else {
            httpRequest.changeSessionId();
        }
        session.setAttribute(SESSION_ACCOUNT_ID, accountId);
    }

    private AccountResponse publicAccount(Account account) {
        return new AccountResponse(account.getId(), account.getUsername());
    }

    private ResponseEntity<Result<AccountResponse>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Result.failure(ErrorCode.UNAUTHORIZED, SESSION_REQUIRED_MESSAGE));
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
