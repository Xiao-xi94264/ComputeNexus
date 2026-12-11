package com.computenexus.membership;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.service.TeamMembershipAccessService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 成员管理门禁的测试入口（只在测试上下文注册，不随正式应用启动）。
 *
 * <p>本票只交付门禁本身，直接添加与移除成员的处理器由后续票实现。为了按验收标准用真实 HTTP
 * 请求验证「调用成员管理操作时返回权限拒绝」，这里提供一条最小探针：形状与将来的成员管理操作一致
 * （登录态 + 请求指定团队 + 目标账号），但只调用门禁、回显判断结果，不写任何数据。
 */
@RestController
@RequestMapping("/api/v1/test/teams")
class MembershipGateTestController {

    private final TeamMembershipAccessService teamMembershipAccessService;

    MembershipGateTestController(TeamMembershipAccessService teamMembershipAccessService) {
        this.teamMembershipAccessService = teamMembershipAccessService;
    }

    /**
     * 模拟一次成员管理操作：先过门禁，通过后回显当前操作人与目标账号。
     */
    @PostMapping("/{teamId}/membership-management")
    ResponseEntity<Result<ProbeResponse>> manageMembership(@PathVariable Long teamId,
                                                           @RequestBody(required = false) ProbeRequest body,
                                                           HttpServletRequest httpRequest) {
        try {
            Account manager = teamMembershipAccessService.requireMemberManager(teamId, httpRequest);
            Long targetAccountId = body == null ? null : body.targetAccountId();
            return ResponseEntity.ok(Result.success(
                    new ProbeResponse(teamId, manager.getId(), targetAccountId)));
        } catch (BizException e) {
            HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
            return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
        }
    }

    /** 探针请求体：本次成员管理操作的目标账号编号。 */
    record ProbeRequest(Long targetAccountId) {
    }

    /** 探针响应体：门禁放行时的团队编号、当前操作人编号与目标账号编号。 */
    record ProbeResponse(Long teamId, Long managerAccountId, Long targetAccountId) {
    }
}
