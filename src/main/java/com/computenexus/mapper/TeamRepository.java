package com.computenexus.mapper;

import com.computenexus.domain.Team;
import org.springframework.data.repository.CrudRepository;

/**
 * 团队仓储。Spring Data JDBC 的 Repository 接口。
 */
public interface TeamRepository extends CrudRepository<Team, Long> {
}
