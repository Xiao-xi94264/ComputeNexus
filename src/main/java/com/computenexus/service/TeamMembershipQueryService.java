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
 * 团队不存在返回 {@code 404 TEAM_NOT_FOUND}；在团队范围内但不是负责人返回
 * {@code 403 FORBIDDEN}，与 01、02 票的成员管理口径一致。普通成员只能查询本人的关系，
 * 不经本入口读取其他成员。
 *
 * <p>列表包含已移除、已退出、账号已禁用的历史关系，状态字段用于区分当前有效成员；
 * 这样负责人移除成员后，一次查询即可看到本次结果与既往关系。
 */
@Service
public class TeamMembershipQueryService {

    private static final String TEAM_ID_MESSAGE = "团队编号必须是正整数";

    private static final String TEAM_NOT_FOUND_MESSAGE = "团队不存在";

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
     * @param teamIdRaw 路径中的团队编号，必须是正整数
     * @param page      可选，页码，从 1 开始
     * @param pageSize  可选，单页条数，1 到 100
     * @param accountId 当前登录账号编号，只用于限定范围，不能由请求指定
     * @throws BizException 编号或分页参数非法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      团队不存在返回 {@link ErrorCode#TEAM_NOT_FOUND}；
     *                      不是该团队负责人返回 {@link ErrorCode#FORBIDDEN}
     */
    @Transactional(readOnly = true)
    public PageResponse<TeamMembershipResponse> listMembers(String teamIdRaw, String page, String pageSize,
                                                            long accountId) {
        long teamId = parsePositiveNumber(teamIdRaw);
        PageQuery pageQuery = PageQuery.of(page, pageSize);
        if (teamRepository.findById(teamId).isEmpty()) {
            throw new BizException(ErrorCode.TEAM_NOT_FOUND, TEAM_NOT_FOUND_MESSAGE);
        }
        permissionService.requireTeamOwner(teamId, accountId);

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

    private long parsePositiveNumber(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.INVALID_INPUT, TEAM_ID_MESSAGE);
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.INVALID_INPUT, TEAM_ID_MESSAGE);
        }
        if (value < 1) {
            throw new BizException(ErrorCode.INVALID_INPUT, TEAM_ID_MESSAGE);
        }
        return value;
    }
}
