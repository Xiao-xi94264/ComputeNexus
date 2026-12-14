package com.computenexus.mapper;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

@Component
public class RecommendationConstraintChangeRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public RecommendationConstraintChangeRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 在持有本人需求行锁时保存变更前的输入，以及本人明确确认的变更项。 */
    public void record(long requestId, String confirmedChanges, Instant recordedAt) {
        jdbcTemplate.update("""
                INSERT INTO recommendation_constraint_change
                    (recommendation_request_id, previous_revision, must_satisfy_conditions,
                     rental_duration_hours, budget_amount, currency, confirmed_changes, recorded_at)
                SELECT id, revision, must_satisfy_conditions, rental_duration_hours, budget_amount,
                       currency, :confirmedChanges, :recordedAt
                FROM recommendation_request
                WHERE id = :requestId
                """, new MapSqlParameterSource("requestId", requestId)
                .addValue("confirmedChanges", confirmedChanges)
                .addValue("recordedAt", Timestamp.from(recordedAt)));
    }

    public List<ConstraintChange> findByRequestId(long requestId) {
        return jdbcTemplate.query("""
                SELECT previous_revision, must_satisfy_conditions, rental_duration_hours, budget_amount,
                       currency, confirmed_changes, recorded_at
                FROM recommendation_constraint_change
                WHERE recommendation_request_id = :requestId
                ORDER BY previous_revision
                """, new MapSqlParameterSource("requestId", requestId), (rs, rowNum) ->
                new ConstraintChange(rs.getInt("previous_revision"), rs.getString("must_satisfy_conditions"),
                        rs.getBigDecimal("rental_duration_hours"), rs.getBigDecimal("budget_amount"),
                        rs.getString("currency"), rs.getString("confirmed_changes"),
                        rs.getTimestamp("recorded_at").toInstant()));
    }

    public record ConstraintChange(int previousRevision, String previousConditions, BigDecimal previousRentalDurationHours,
                                   BigDecimal previousBudgetAmount, String previousCurrency, String confirmedChanges,
                                   Instant recordedAt) {
    }
}
