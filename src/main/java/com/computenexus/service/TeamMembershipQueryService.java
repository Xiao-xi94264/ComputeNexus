package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.TeamMembership;
import com.computenexus.dto.PageQuery;
import com.computenexus.dto.PageResponse;
import com.computenexus.dto.TeamMembershipResponse;
import com.computenexus.mapper.TeamMembershipQueryRepository;
import com.computenexus.mapper.TeamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 团队成员关系查询：所属团队负责人按团队回查成员与状态。
 *
 * <p>查看范围只给所属团队负责人（规格第 1 节「查看成员关系」属负责人权限）：
 * 团队不存在或当前账号不在该团队范围内返回 {@code 404 TEAM_NOT_FOUND}；
 * 在团队范围内但不是负责人（有效成员）返回 {@code 403 FORBIDDEN}。
 * 普通成员只能查询本人的关系，不经本入口读取其他成员；已离队的原成员失去团队范围，
 * 与团队预算读取同口径按不可见 404 处理。
 *
 * <p>列表包含已移除、已退出、账号已禁用的历史关系，状态字段用于区分当前有效成员；
 * 这样负责人移除成员后，一次查询即可看到本次结果与既往关系。
 */
@Service
public class TeamMembershipQueryService {

    private static final String TEAM_NOT_VISIBLE_MESSAGE = "团队不存在或当前账号不在该团队的查看范围内";

    private static final String OWNER_REQUIRED_MESSAGE = "只有所属团队负责人可以查看成员关系";

    private final TeamRepository teamRepository;

    private final TeamMembershipQueryRepository teamMembershipQueryRepository;

    private final PermissionService permissionService;

    public TeamMembershipQueryService(TeamRepository teamRepository,
                                      TeamMembershipQueryRepository teamMembershipQueryRepository,
                                      PermissionService permissionService) {
        this.teamRepository = teamRepository;
        this.teamMembershipQueryRepository = teamMembershipQueryRepository;
        this.permissionService = permissionService;
    }

    /**
     * 分页读取团队的全部成员关系与状态。
     *
     * @param teamId   路径中的团队编号，由入口先解析为正整数
     * @param page     可选，页码，从 1 开始
     * @param pageSize 可选，单页条数，1 到 100
     * @param accountId 当前登录账号编号，只用于限定范围，不能由请求指定
     * @throws BizException 分页参数非法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      团队不存在或当前账号不在团队范围内返回 {@link ErrorCode#TEAM_NOT_FOUND}；
     *                      在团队范围内但不是负责人返回 {@link ErrorCode#FORBIDDEN}
     */
    @Transactional(readOnly = true)
    public PageResponse<TeamMembershipResponse> listMembers(long teamId, String page, String pageSize,
                                                            long accountId) {
        PageQuery pageQuery = PageQuery.of(page, pageSize);
        if (teamRepository.findById(teamId).isEmpty()) {
            throw new BizException(ErrorCode.TEAM_NOT_FOUND, TEAM_NOT_VISIBLE_MESSAGE);
        }
        // 范围判定与团队预算读取同口径：负责人之外只认有效成员，其余按不可见处理。
        if (!permissionService.isTeamOwner(teamId, accountId)) {
            if (permissionService.isActiveMember(teamId, accountId)) {
                throw new BizException(ErrorCode.FORBIDDEN, OWNER_REQUIRED_MESSAGE);
            }
            throw new BizException(ErrorCode.TEAM_NOT_FOUND, TEAM_NOT_VISIBLE_MESSAGE);
        }

        long totalItems = teamMembershipQueryRepository.countByTeamId(teamId);
        List<TeamMembershipResponse> items = teamMembershipQueryRepository
                .findPage(teamId, pageQuery.pageSize(), pageQuery.offset())
                .stream()
                .map(this::toResponse)
                .toList();
        return new PageResponse<>(items, pageQuery.page(), pageQuery.pageSize(), totalItems,
                pageQuery.totalPages(totalItems));
    }

    private TeamMembershipResponse toResponse(TeamMembership membership) {
        return TeamMembershipResponse.from(membership, membership.getUsername());
    }
}
