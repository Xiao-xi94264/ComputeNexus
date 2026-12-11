package com.computenexus.mapper;

import com.computenexus.domain.Project;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/**
 * 项目仓储。Spring Data JDBC 的 Repository 接口。
 */
public interface ProjectRepository extends CrudRepository<Project, Long> {

    /**
     * 按名称与所属团队查询项目，供种子入口判断是否已存在同名项目。
     * 项目名称不设唯一约束，可能同名多条，取编号最小的一条作为既有记录。
     */
    @Query("SELECT id, name, team_id FROM project "
            + "WHERE name = :name AND team_id = :teamId ORDER BY id LIMIT 1")
    Optional<Project> findFirstByNameAndTeamId(@Param("name") String name, @Param("teamId") Long teamId);
}
