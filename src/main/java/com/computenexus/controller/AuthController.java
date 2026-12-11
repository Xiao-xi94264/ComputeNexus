package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.RegisterRequest;
import com.computenexus.dto.RegisterResponse;
import com.computenexus.service.AccountService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口。注册成功返回 201，业务异常在 controller 内捕获转为统一返回体。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AccountService accountService;

    public AuthController(AccountService accountService) {
        this.accountService = accountService;
    }

    @PostMapping("/register")
    public ResponseEntity<Result<RegisterResponse>> register(@RequestBody RegisterRequest request) {
        try {
            Account account = accountService.register(request);
            RegisterResponse data = new RegisterResponse(account.getId(), account.getUsername());
            return ResponseEntity.status(HttpStatus.CREATED).body(Result.success(data));
        } catch (BizException e) {
            HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
            return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
        }
    }
}
