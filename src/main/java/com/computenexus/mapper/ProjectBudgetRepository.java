package com.computenexus.mapper;

import com.computenexus.domain.ProjectBudget;
import org.springframework.data.repository.CrudRepository;

import java.util.Optional;

/**
 * 项目预算仓储。团队与项目的组合唯一，按两者组合至多查到一条记录。
 */
public interface ProjectBudgetRepository extends CrudRepository<ProjectBudget, Long> {

    Optional<ProjectBudget> findByTeamIdAndProjectId(Long teamId, Long projectId);
}
