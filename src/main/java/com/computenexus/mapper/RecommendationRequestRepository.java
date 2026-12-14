package com.computenexus.mapper;

import com.computenexus.domain.RecommendationRequest;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/**
 * 选型需求只读仓储。
 *
 * <p>本人查询和写入前加锁都限定编号与所属账号。
 */
public interface RecommendationRequestRepository extends Repository<RecommendationRequest, Long> {

    /**
     * 按编号与所属账号读取选型需求；账号不符时与编号不存在一样返回空。
     */
    Optional<RecommendationRequest> findByIdAndAccountId(long id, long accountId);

    /** 在修改本人输入前锁定需求行，并读取此前已提交的回答。 */
    @Query("""
            SELECT id, account_id, content, must_satisfy_conditions, sort_preferences, status,
                   rental_duration_hours, budget_amount, currency, recorded_at, revision
            FROM recommendation_request
            WHERE id = :id AND account_id = :accountId
            FOR UPDATE
            """)
    Optional<RecommendationRequest> findOwnForUpdate(@Param("id") long id, @Param("accountId") long accountId);
}
