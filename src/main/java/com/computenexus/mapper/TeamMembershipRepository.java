package com.computenexus.mapper;

import com.computenexus.domain.TeamMembership;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/**
 * 团队成员关系仓储。Spring Data JDBC 的 Repository 接口。
 */
public interface TeamMembershipRepository extends CrudRepository<TeamMembership, Long> {

    /**
     * 按团队与账号查询当前关系，用于判断成员身份；同一组合唯一，故至多一条。
     */
    @Query("SELECT id, team_id, account_id, status FROM team_membership "
            + "WHERE team_id = :teamId AND account_id = :accountId")
    Optional<TeamMembership> findByTeamIdAndAccountId(@Param("teamId") Long teamId,
                                                      @Param("accountId") Long accountId);

    /**
     * 把成员关系从期望状态流转到目标状态：只有当前状态仍等于期望状态时才写入，
     * 影响行数为 0 表示关系已被并发改变或已是别的状态。
     *
     * <p>移除成员用这一条谓词把 {@code ACTIVE} 改写为 {@code REMOVED}，重复移除与并发移除
     * 都不会产生第二次写入，由数据库条件更新保证，而不只依赖读取时的检查。
     *
     * @return 实际写入的行数；为 0 时调用方应按状态冲突拒绝
     */
    @Modifying
    @Query("UPDATE team_membership SET status = :target WHERE id = :id AND status = :expected")
    int updateStatusIfCurrent(@Param("id") Long id, @Param("expected") String expected,
                              @Param("target") String target);
}
