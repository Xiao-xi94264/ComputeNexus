package com.computenexus.mapper;

import com.computenexus.domain.RecommendationRequest;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.util.Objects;

/**
 * 选型需求写入仓储。
 *
 * <p>与只读的 {@link RecommendationRequestRepository} 分开：读取入口只有「编号 + 所属账号」
 * 一条，不因本类新增写入而暴露按编号单独读取或全表读取的方法。
 * 写入包含新建需求、保存补答或保存已确认的条件与筛选状态。
 */
@Component
public class RecommendationRequestWriteRepository {

    private static final String INSERT = """
            INSERT INTO recommendation_request
                (account_id, content, must_satisfy_conditions, sort_preferences, status,
                 rental_duration_hours, budget_amount, currency, recorded_at)
            VALUES
                (:accountId, :content, :mustSatisfyConditions, :sortPreferences, :status,
                 :rentalDurationHours, :budgetAmount, :currency, :recordedAt)
            """;

    private static final String UPDATE_INPUT_AND_STATUS = """
            UPDATE recommendation_request
            SET rental_duration_hours = :rentalDurationHours, budget_amount = :budgetAmount,
                currency = :currency, status = :status,
                must_satisfy_conditions = :mustSatisfyConditions, revision = :revision
            WHERE id = :id
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public RecommendationRequestWriteRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 写入一条新选型需求并返回自增编号。
     */
    public long insert(RecommendationRequest request) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("accountId", request.getAccountId())
                .addValue("content", request.getContent())
                .addValue("mustSatisfyConditions", request.getMustSatisfyConditions())
                .addValue("sortPreferences", request.getSortPreferences())
                .addValue("status", request.getStatus().name())
                .addValue("rentalDurationHours", request.getRentalDurationHours())
                .addValue("budgetAmount", request.getBudgetAmount())
                .addValue("currency", request.getCurrency())
                .addValue("recordedAt", Timestamp.from(request.getRecordedAt()));
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(INSERT, params, keyHolder, new String[]{"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "新建选型需求应返回自增编号").longValue();
    }

    /**
     * 按已保存的选型需求更新本人补充的输入与状态。
     *
     * <p>调用方持有本人需求行锁，按本次确认或补答更新对应输入和状态。
     *
     * @return 实际写入的行数；0 表示该需求已不存在
     */
    public int updateInputAndStatus(RecommendationRequest request) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", request.getId())
                .addValue("mustSatisfyConditions", request.getMustSatisfyConditions())
                .addValue("revision", request.getRevision())
                .addValue("rentalDurationHours", request.getRentalDurationHours())
                .addValue("budgetAmount", request.getBudgetAmount())
                .addValue("currency", request.getCurrency())
                .addValue("status", request.getStatus().name());
        return jdbcTemplate.update(UPDATE_INPUT_AND_STATUS, params);
    }
}
