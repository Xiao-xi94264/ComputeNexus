package com.computenexus.controller;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.AddMemberRequest;
import com.computenexus.dto.PageResponse;
import com.computenexus.dto.TeamMembershipResponse;
import com.computenexus.dto.TeamOwnerCheckResponse;
import com.computenexus.service.CurrentAccountService;
import com.computenexus.service.MemberAdditionResult;
import com.computenexus.service.MemberRemovalService;
import com.computenexus.service.TeamMembershipAccessService;
import com.computenexus.service.TeamMembershipQueryService;
import com.computenexus.service.TeamMembershipService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 团队接口：团队负责人验证入口、负责人按唯一用户名直接添加成员、成员列表回查与直接移除成员。
 * 身份只来自服务端会话：未登录返回 401，非该团队负责人返回 403。
 */
@RestController
@RequestMapping("/api/v1/teams")
public class TeamController {

    private final CurrentAccountService currentAccountService;

    private final TeamMembershipAccessService teamMembershipAccessService;

    private final TeamMembershipService teamMembershipService;

    private final TeamMembershipQueryService teamMembershipQueryService;

    private final MemberRemovalService memberRemovalService;

    public TeamController(CurrentAccountService currentAccountService,
                          TeamMembershipAccessService teamMembershipAccessService,
                          TeamMembershipService teamMembershipService,
                          TeamMembershipQueryService teamMembershipQueryService,
                          MemberRemovalService memberRemovalService) {
        this.currentAccountService = currentAccountService;
        this.teamMembershipAccessService = teamMembershipAccessService;
        this.teamMembershipService = teamMembershipService;
        this.teamMembershipQueryService = teamMembershipQueryService;
        this.memberRemovalService = memberRemovalService;
    }

    @GetMapping("/{teamId}/owner-check")
    public ResponseEntity<Result<TeamOwnerCheckResponse>> ownerCheck(@PathVariable Long teamId,
                                                                     HttpServletRequest httpRequest) {
        try {
            // 与成员管理操作共用入口：管理员身份不豁免本校验，负责人身份只由目标团队的 owner_account_id 判定。
            teamMembershipAccessService.requireMemberManagementOwner(teamId, httpRequest);
            return ResponseEntity.ok(Result.success(new TeamOwnerCheckResponse(teamId)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 直接添加成员：先校验当前账号是目标团队负责人，再按用户名定位已注册账号。
     * 新建关系返回 201，重复添加已有效成员幂等返回 200 与既有关系。
     */
    @PostMapping("/{teamId}/members")
    public ResponseEntity<Result<TeamMembershipResponse>> addMember(
            @PathVariable Long teamId,
            @RequestBody(required = false) AddMemberRequest requestBody,
            HttpServletRequest httpRequest) {
        try {
            teamMembershipAccessService.requireMemberManagementOwner(teamId, httpRequest);
            String username = requestBody == null ? null : requestBody.getUsername();
            MemberAdditionResult addition = teamMembershipService.addMember(teamId, username);
            TeamMembershipResponse response =
                    TeamMembershipResponse.from(addition.membership(), addition.username());
            HttpStatus status = addition.created() ? HttpStatus.CREATED : HttpStatus.OK;
            return ResponseEntity.status(status).body(Result.success(response));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 成员列表：所属团队负责人分页回查本团队的全部成员关系与状态（规格第 4 节）。
     * 未登录 401；团队不存在 404 TEAM_NOT_FOUND；在团队范围内但不是负责人 403；
     * 页码或分页大小非法 400 INVALID_INPUT。列表按关系编号升序，含已移除等历史关系。
     */
    @GetMapping("/{teamId}/members")
    public ResponseEntity<Result<PageResponse<TeamMembershipResponse>>> listMembers(
            @PathVariable("teamId") String teamIdRaw,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            HttpServletRequest httpRequest) {
        try {
            // 编号解析先于登录校验：与移除入口同口径，路径编号非法一律 400，不落到容器默认错误页。
            long teamId = parseTeamId(teamIdRaw);
            // 门禁先于查询：未登录时不读取任何成员记录。
            Account account = currentAccountService.requireCurrentAccount(httpRequest);
            return ResponseEntity.ok(Result.success(
                    teamMembershipQueryService.listMembers(teamId, page, pageSize, account.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 直接移除成员：先校验当前账号是目标团队负责人，再把目标成员关系置为已移除，
     * 并在同一事务内处理该成员的在途算力申请。200 返回已移除状态。
     */
    @PostMapping("/{teamId}/members/{membershipId}/removal")
    public ResponseEntity<Result<TeamMembershipResponse>> removeMember(
            @PathVariable("teamId") String teamIdRaw,
            @PathVariable("membershipId") String membershipId,
            HttpServletRequest httpRequest) {
        try {
            long teamId = parseTeamId(teamIdRaw);
            Account owner = teamMembershipAccessService.requireMemberManagementOwner(teamId, httpRequest);
            return ResponseEntity.ok(Result.success(
                    memberRemovalService.removeMember(teamId, membershipId, owner.getId())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 团队编号按字符串接收再解析：与成员列表、移除两个入口共用同一口径，
     * 非正整数返回 400 {@code INVALID_INPUT}，不落到容器的默认错误页。
     */
    private long parseTeamId(String raw) {
        if (raw != null && !raw.isBlank()) {
            try {
                long value = Long.parseLong(raw.trim());
                if (value >= 1) {
                    return value;
                }
            } catch (NumberFormatException ignored) {
                // 落到下方统一抛出，不区分「非数字」与「非正数」，避免泄露解析细节。
            }
        }
        throw new BizException(ErrorCode.INVALID_INPUT, "团队编号必须是正整数");
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        HttpStatus status = HttpStatus.valueOf(e.getErrorCode().getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(e.getErrorCode(), e.getMessage()));
    }
}
