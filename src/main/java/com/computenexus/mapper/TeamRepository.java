package com.computenexus.mapper;

import com.computenexus.domain.Team;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/**
 * 团队仓储。Spring Data JDBC 的 Repository 接口。
 */
public interface TeamRepository extends CrudRepository<Team, Long> {

    /**
     * 按团队名称与负责人账号查询团队，供种子入口判断本次种子团队是否已入库。
     * 团队名称按规格不设唯一约束，可能同名多条，取编号最小的一条作为既有记录。
     */
    @Query("SELECT id, name, owner_account_id, simulated_business_data FROM team "
            + "WHERE name = :name AND owner_account_id = :ownerAccountId ORDER BY id LIMIT 1")
    Optional<Team> findFirstByNameAndOwnerAccountId(@Param("name") String name,
                                                    @Param("ownerAccountId") Long ownerAccountId);
}
