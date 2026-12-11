package com.computenexus.mapper;

import com.computenexus.domain.RecommendationRequest;
import org.springframework.data.repository.Repository;

import java.util.Optional;

/**
 * 选型需求只读仓储。
 *
 * <p>继承 {@link Repository} 标记接口而不是 {@code CrudRepository}：本人查询只有
 * 「编号 + 所属账号」一个入口，不暴露按编号单独读取或全表读取的方法，
 * 调用方无法绕过本人范围。写入留给后续建单票，届时另加写入方法。
 */
public interface RecommendationRequestRepository extends Repository<RecommendationRequest, Long> {

    /**
     * 按编号与所属账号读取选型需求；账号不符时与编号不存在一样返回空。
     */
    Optional<RecommendationRequest> findByIdAndAccountId(long id, long accountId);
}
