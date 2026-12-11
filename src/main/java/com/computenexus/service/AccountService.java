package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.PasswordHasher;
import com.computenexus.domain.Account;
import com.computenexus.dto.RegisterRequest;
import com.computenexus.mapper.AccountRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 账号服务：注册、判重与密码哈希。
 */
@Service
public class AccountService {

    private final AccountRepository accountRepository;

    private final PasswordHasher passwordHasher;

    /** 用户名/密码在数据库 VARCHAR(255) 列上的长度上限。 */
    private static final int MAX_FIELD_LENGTH = 255;

    private static final String USERNAME_CONFLICT_MESSAGE = "用户名已存在";

    public AccountService(AccountRepository accountRepository, PasswordHasher passwordHasher) {
        this.accountRepository = accountRepository;
        this.passwordHasher = passwordHasher;
    }

    /**
     * 注册账号。用户名不区分大小写判重：先查库判重，
     * 数据库唯一约束作为最终兜底，捕获唯一约束违反也转 409。
     */
    @Transactional
    public Account register(RegisterRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求体不能为空");
        }

        String username = trimToNull(request.getUsername());
        String password = trimToNull(request.getPassword());

        if (username == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "用户名不能为空");
        }
        if (password == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "密码不能为空");
        }
        if (username.length() > MAX_FIELD_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST, "用户名长度不能超过 " + MAX_FIELD_LENGTH + " 个字符");
        }
        if (password.length() > MAX_FIELD_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST, "密码长度不能超过 " + MAX_FIELD_LENGTH + " 个字符");
        }

        if (accountRepository.findByUsernameIgnoreCase(username).isPresent()) {
            throw new BizException(ErrorCode.CONFLICT, USERNAME_CONFLICT_MESSAGE);
        }

        String passwordHash = passwordHasher.hash(password);
        Account account = new Account(username, passwordHash);
        try {
            return accountRepository.save(account);
        } catch (DuplicateKeyException e) {
            // 并发下数据库唯一约束兜底判重。
            throw new BizException(ErrorCode.CONFLICT, USERNAME_CONFLICT_MESSAGE);
        }
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
