package com.computenexus.mapper;

import com.computenexus.domain.TeamBudget;
import org.springframework.data.repository.CrudRepository;

import java.util.Optional;

/**
 * 团队预算仓储。团队唯一，按团队编号至多查到一条记录。
 */
public interface TeamBudgetRepository extends CrudRepository<TeamBudget, Long> {

    Optional<TeamBudget> findByTeamId(Long teamId);
}
