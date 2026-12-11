package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 当前登录账号读取。身份只来自服务端会话，请求参数、请求头与请求体不能指定当前用户。
 * 会话中只保存账号编号，读取时按编号回查账号；账号已被删除时按未登录处理并清掉会话身份。
 */
@Service
public class CurrentAccountService {

    /** 会话中保存账号编号的属性名。 */
    public static final String SESSION_ACCOUNT_ID = "computenexus.accountId";

    private static final String SESSION_REQUIRED_MESSAGE = "未登录或会话已失效";

    private final AccountService accountService;

    public CurrentAccountService(AccountService accountService) {
        this.accountService = accountService;
    }

    /**
     * 读取当前登录账号；无会话、会话无效、会话指向的账号已不存在时返回空。
     */
    public Optional<Account> findCurrentAccount(HttpServletRequest request) {
        if (request == null) {
            return Optional.empty();
        }
        HttpSession session = request.getSession(false);
        Object accountId = session == null ? null : session.getAttribute(SESSION_ACCOUNT_ID);
        if (!(accountId instanceof Long id)) {
            return Optional.empty();
        }

        Optional<Account> account = accountService.findById(id);
        if (account.isEmpty()) {
            // 会话指向的账号已不存在，按未登录处理并清掉会话身份。
            session.invalidate();
        }
        return account;
    }

    /**
     * 需要登录的入口使用：取不到当前账号即抛出 401。
     */
    public Account requireCurrentAccount(HttpServletRequest request) {
        return requireCurrentAccount(request, ErrorCode.UNAUTHORIZED);
    }

    /**
     * 需要登录的入口使用：取不到当前账号时按调用方给定的错误码抛出。
     *
     * <p>地基入口用数字码 {@code 401}；各功能规格第 4 节要求符号码（如 {@code AUTH_REQUIRED}），
     * 由对应入口传入自己的错误码，会话读取规则保持一致。
     */
    public Account requireCurrentAccount(HttpServletRequest request, ErrorCode missingSessionCode) {
        return findCurrentAccount(request)
                .orElseThrow(() -> new BizException(missingSessionCode, SESSION_REQUIRED_MESSAGE));
    }
}
