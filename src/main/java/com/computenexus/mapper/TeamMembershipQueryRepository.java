package com.computenexus.mapper;

import com.computenexus.domain.TeamMembership;
import com.computenexus.domain.TeamMembershipStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * 团队成员关系列表查询：按所属团队取一页关系与状态，并统计总数。
 *
 * <p>列表需要同时给出账号用户名，单表实体不带这一列，因此使用联查账号的显式 SQL，
 * 而不是派生的查询方法。排序按关系编号升序，使翻页结果稳定可复现。
 * 关系本身（含已移除、已退出、账号已禁用）全部返回，由状态字段区分当前成员与历史，
 * 便于负责人在移除后仍可回查。
 */
@Component
public class TeamMembershipQueryRepository {

    private static final String SELECT_WITH_USERNAME = """
            SELECT m.id, m.team_id, m.account_id, m.status, a.username
            FROM team_membership m
            JOIN account a ON a.id = m.account_id
            WHERE m.team_id = :teamId
            ORDER BY m.id
            LIMIT :limit OFFSET :offset
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public TeamMembershipQueryRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 取团队的一页成员关系。
     *
     * @param limit  本页最多返回条数
     * @param offset 跳过的记录数，用 long 避免页码过大时溢出
     */
    public List<TeamMembership> findPage(long teamId, int limit, long offset) {
        return jdbcTemplate.query(SELECT_WITH_USERNAME, new MapSqlParameterSource()
                .addValue("teamId", teamId)
                .addValue("limit", limit)
                .addValue("offset", offset), this::mapMembership);
    }

    /**
     * 统计团队的成员关系总数，用于计算分页信息。
     */
    public long countByTeamId(long teamId) {
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM team_membership WHERE team_id = :teamId",
                new MapSqlParameterSource("teamId", teamId), Long.class);
        return total == null ? 0L : total;
    }

    private TeamMembership mapMembership(ResultSet rs, int rowNum) throws SQLException {
        TeamMembership membership = new TeamMembership();
        membership.setId(rs.getLong("id"));
        membership.setTeamId(rs.getLong("team_id"));
        membership.setAccountId(rs.getLong("account_id"));
        membership.setStatus(TeamMembershipStatus.valueOf(rs.getString("status")));
        membership.setUsername(rs.getString("username"));
        return membership;
    }
}
