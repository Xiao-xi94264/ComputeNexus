package com.computenexus.service;

import com.computenexus.domain.Account;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;

/**
 * 团队成员管理的权限入口：把「从服务端会话读取当前账号」与「校验请求指定团队的负责人身份」
 * 接成一个可复用入口，供直接添加成员、直接移除成员等成员管理操作共用。
 *
 * <p>判定口径：
 * <ul>
 *   <li>当前账号只来自服务端会话，请求参数、请求头与请求体都不能指定操作人；取不到即 401。</li>
 *   <li>目标团队由请求指定，不从「当前账号的成员关系」反推。</li>
 *   <li>负责人资格按目标团队的 {@code owner_account_id} 判定，不要求该账号另有有效成员记录；
 *       平台管理员标记、其他团队的负责人身份都不豁免。</li>
 * </ul>
 *
 * <p>本入口只回答「当前账号能否管理该团队的成员」，不读写成员关系，也不改变任何业务状态。
 */
@Service
public class TeamMembershipAccessService {

    private final CurrentAccountService currentAccountService;

    private final PermissionService permissionService;

    public TeamMembershipAccessService(CurrentAccountService currentAccountService,
                                       PermissionService permissionService) {
        this.currentAccountService = currentAccountService;
        this.permissionService = permissionService;
    }

    /**
     * 成员管理权限校验：要求已登录，且当前账号是请求所指定团队的负责人。
     *
     * @param teamId  请求指定的目标团队编号
     * @param request 当前请求，用于读取服务端会话
     * @return 通过校验的当前账号，供上层记录操作人
     * @throws com.computenexus.common.BizException 未登录或会话失效时 401；非该团队负责人时 403
     */
    public Account requireMemberManagementOwner(Long teamId, HttpServletRequest request) {
        Account account = currentAccountService.requireCurrentAccount(request);
        permissionService.requireTeamOwner(teamId, account.getId());
        return account;
    }
}
