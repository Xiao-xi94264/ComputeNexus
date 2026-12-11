package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;

/**
 * 管理员接口的统一门禁，供本功能及后续管理员接口复用。
 *
 * <p>顺序固定：先用 {@link CurrentAccountService#requireCurrentAccount(HttpServletRequest)}
 * 从服务端会话取当前账号，再用 {@link PermissionService#requireAdmin(Account)} 校验管理员标记。
 * 调用方只有在门禁返回之后才处理查询，因此 401 与 403 都不会进入查询逻辑。
 *
 * <p>错误码映射只在本类发生一次：规格第 4 节要求管理员接口的失败返回符号码
 * {@code AUTH_REQUIRED}／{@code FORBIDDEN}，而 {@link CurrentAccountService} 与
 * {@link PermissionService} 的既有失败码是数字码 {@code 401}／{@code 403}。
 * 映射留在门禁内，后续管理员接口复用本类即可得到一致的结果，其余入口不受影响。
 * 不属于这两个失败点的业务异常原样抛出，避免把无关错误吞成 401 或 403。
 */
@Service
public class AdminAccessGuard {

    private final CurrentAccountService currentAccountService;

    private final PermissionService permissionService;

    public AdminAccessGuard(CurrentAccountService currentAccountService, PermissionService permissionService) {
        this.currentAccountService = currentAccountService;
        this.permissionService = permissionService;
    }

    /**
     * 管理员接口的门禁：通过时正常返回，未通过时抛出映射后的业务异常。
     *
     * <p>两个被调方法各自只抛一个失败码：{@link CurrentAccountService#requireCurrentAccount} 只抛
     * {@link ErrorCode#UNAUTHORIZED}，{@link PermissionService#requireAdmin(Account)} 只抛
     * {@link ErrorCode#FORBIDDEN}，因此这里按失败点直接换成规格约定的符号码。
     *
     * @throws BizException 未登录或会话无效返回 {@link ErrorCode#ADMIN_AUTH_REQUIRED}；
     *                      已登录但没有管理员权限返回 {@link ErrorCode#ADMIN_FORBIDDEN}
     */
    public void requireAdmin(HttpServletRequest request) {
        Account account;
        try {
            account = currentAccountService.requireCurrentAccount(request);
        } catch (BizException e) {
            throw new BizException(ErrorCode.ADMIN_AUTH_REQUIRED, e.getMessage());
        }
        try {
            permissionService.requireAdmin(account);
        } catch (BizException e) {
            throw new BizException(ErrorCode.ADMIN_FORBIDDEN, e.getMessage());
        }
    }
}
