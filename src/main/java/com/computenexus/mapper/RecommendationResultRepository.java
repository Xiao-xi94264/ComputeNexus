package com.computenexus.mapper;

import com.computenexus.common.DomesticCurrency;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.RecommendationResult;
import com.computenexus.domain.RecommendationResultStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;

/**
 * 推荐结果仓储：追加一次筛选产生的候选行，并按选型需求读取本次结果。
 *
 * <p>配置保存在结果行里。读取联查方案取得当前入口状态与地址，由服务层判断地址可见性。
 * 结果按编号升序返回，保持筛选时的保存顺序。
 */
@Component
public class RecommendationResultRepository {

    private static final String INSERT = """
            INSERT INTO recommendation_result
                (recommendation_request_id, revision, offer_id, quote_id, gpu_model_name, gpu_count, configuration,
                 estimated_total_cost, currency,
                 status, unmet_conditions, pending_items, sort_basis, assumptions, recorded_at)
            VALUES
                (:requestId, :revision, :offerId, :quoteId, :gpuModelName, :gpuCount, :configuration,
                 :estimatedTotalCost, :currency,
                 :status, :unmetConditions, :pendingItems, :sortBasis, :assumptions, :recordedAt)
            """;

    private static final String SELECT_BY_REQUEST = """
            SELECT r.id, r.recommendation_request_id, r.offer_id, r.quote_id, r.estimated_total_cost,
                   r.currency, r.status, r.unmet_conditions, r.pending_items, r.sort_basis,
                   r.assumptions, r.recorded_at,
                   r.gpu_count, r.configuration, r.gpu_model_name, o.entry_status,
                   CASE WHEN r.currency = :currency AND (%s)
                        THEN o.rental_entry_url END AS rental_entry_url
            FROM recommendation_result r
            JOIN offer o ON o.id = r.offer_id
            JOIN platform p ON p.id = o.platform_id
            %s
            WHERE r.recommendation_request_id = :requestId AND r.revision = :revision
            ORDER BY r.id
            """.formatted(OfferRepository.PUBLIC_ELIGIBILITY, OfferRepository.JOIN_LATEST_QUOTE);

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public RecommendationResultRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 追加一条推荐结果并返回自增编号。
     */
    public long insert(RecommendationResult result, int revision) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("requestId", result.getRecommendationRequestId())
                .addValue("revision", revision)
                .addValue("offerId", result.getOfferId())
                .addValue("quoteId", result.getQuoteId())
                .addValue("gpuModelName", result.getGpuModelName())
                .addValue("gpuCount", result.getGpuCount())
                .addValue("configuration", result.getConfiguration())
                .addValue("estimatedTotalCost", result.getEstimatedTotalCost())
                .addValue("currency", result.getCurrency())
                .addValue("status", result.getStatus().name())
                .addValue("unmetConditions", result.getUnmetConditions())
                .addValue("pendingItems", result.getPendingItems())
                .addValue("sortBasis", result.getSortBasis())
                .addValue("assumptions", result.getAssumptions())
                .addValue("recordedAt", Timestamp.from(result.getRecordedAt()));
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(INSERT, params, keyHolder, new String[]{"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "新建推荐结果应返回自增编号").longValue();
    }

    /**
     * 按选型需求读取本次筛选结果，按结果编号升序。
     */
    public List<RecommendationResult> findByRequestIdAndRevision(long requestId, int revision) {
        var params = new MapSqlParameterSource("requestId", requestId).addValue("revision", revision)
                .addValue("currency", DomesticCurrency.CNY);
        return jdbcTemplate.query(SELECT_BY_REQUEST, params, this::mapResult);
    }

    private RecommendationResult mapResult(ResultSet rs, int rowNum) throws SQLException {
        RecommendationResult result = new RecommendationResult();
        result.setId(rs.getLong("id"));
        result.setRecommendationRequestId(rs.getLong("recommendation_request_id"));
        result.setOfferId(rs.getLong("offer_id"));
        result.setQuoteId(rs.getLong("quote_id"));
        result.setEstimatedTotalCost(rs.getBigDecimal("estimated_total_cost"));
        result.setCurrency(rs.getString("currency"));
        result.setStatus(RecommendationResultStatus.valueOf(rs.getString("status")));
        result.setUnmetConditions(rs.getString("unmet_conditions"));
        result.setPendingItems(rs.getString("pending_items"));
        result.setSortBasis(rs.getString("sort_basis"));
        result.setAssumptions(rs.getString("assumptions"));
        Timestamp recordedAt = rs.getTimestamp("recorded_at");
        result.setRecordedAt(recordedAt == null ? null : recordedAt.toInstant());
        result.setGpuCount(rs.getInt("gpu_count"));
        result.setConfiguration(rs.getString("configuration"));
        result.setEntryStatus(OfferEntryStatus.valueOf(rs.getString("entry_status")));
        result.setRentalEntryUrl(rs.getString("rental_entry_url"));
        result.setGpuModelName(rs.getString("gpu_model_name"));
        return result;
    }
}
