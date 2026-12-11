package com.computenexus.mapper;

import com.computenexus.domain.TeamMember;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/**
 * 团队成员关系仓储。Spring Data JDBC 的 Repository 接口。
 */
public interface TeamMemberRepository extends CrudRepository<TeamMember, Long> {

    /**
     * 按团队与账号查询当前关系，用于判断成员身份；同一组合唯一，故至多一条。
     */
    @Query("SELECT id, team_id, account_id, status FROM team_member "
            + "WHERE team_id = :teamId AND account_id = :accountId")
    Optional<TeamMember> findByTeamIdAndAccountId(@Param("teamId") Long teamId, @Param("accountId") Long accountId);
}
