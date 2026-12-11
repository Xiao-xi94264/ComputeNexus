package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.PasswordHasher;
import com.computenexus.domain.Account;
import com.computenexus.dto.LoginRequest;
import com.computenexus.dto.RegisterRequest;
import com.computenexus.mapper.AccountRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * 账号服务：注册、判重、密码哈希与凭据校验。
 */
@Service
public class AccountService {

    private final AccountRepository accountRepository;

    private final PasswordHasher passwordHasher;

    /** 用户名/密码在数据库 VARCHAR(255) 列上的长度上限。 */
    private static final int MAX_FIELD_LENGTH = 255;

    private static final String USERNAME_CONFLICT_MESSAGE = "用户名已存在";

    /** 登录失败统一提示：不区分账号不存在与密码错误，避免暴露账号是否存在。 */
    private static final String LOGIN_FAILED_MESSAGE = "用户名或密码错误";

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

    /**
     * 校验登录凭据。用户名沿用注册时的不区分大小写查找，用户名与密码沿用注册时的首尾空格去除规则。
     * 账号不存在与密码错误统一抛出 401，且提示一致。
     */
    @Transactional(readOnly = true)
    public Account authenticate(LoginRequest request) {
        if (request == null) {
            throw loginFailure();
        }

        String username = trimToNull(request.getUsername());
        String password = trimToNull(request.getPassword());

        // 缺失或超长凭据直接按登录失败处理，不区分参数错误与凭据错误。
        if (username == null || password == null
                || username.length() > MAX_FIELD_LENGTH || password.length() > MAX_FIELD_LENGTH) {
            throw loginFailure();
        }

        Optional<Account> account = accountRepository.findByUsernameIgnoreCase(username);
        if (account.isEmpty()) {
            // 账号不存在时也执行一次同等开销的哈希，避免用响应时间判断账号是否存在。
            passwordHasher.hash(password);
            throw loginFailure();
        }
        if (!passwordHasher.verify(password, account.get().getPasswordHash())) {
            throw loginFailure();
        }
        return account.get();
    }

    /**
     * 按账号编号读取账号，供受保护入口从服务端会话取出身份后回查。
     */
    @Transactional(readOnly = true)
    public Optional<Account> findById(Long id) {
        if (id == null) {
            return Optional.empty();
        }
        return accountRepository.findById(id);
    }

    private BizException loginFailure() {
        return new BizException(ErrorCode.UNAUTHORIZED, LOGIN_FAILED_MESSAGE);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
