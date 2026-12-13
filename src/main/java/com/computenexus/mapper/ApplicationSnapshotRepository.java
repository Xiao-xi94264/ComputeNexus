package com.computenexus.mapper;

import com.computenexus.domain.ApplicationSnapshot;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * 方案和报价快照仓储：初次提交与随后的重提、方案变更各写一版。
 *
 * <p>写入需要取回主键供响应组装，读取按申请编号取适用快照（未被变更引用或其变更已批准的
 * 最新一版），因此使用显式 SQL。快照各列在写入后不再更新。
 */
@Component
public class ApplicationSnapshotRepository {

    /** 适用快照判定：待审批变更关联的快照未生效，被拒绝或取消的快照同样不生效。 */
    private static final String APPLICABLE_CONDITION = """
            FROM application_snapshot s
            LEFT JOIN application_change c ON c.snapshot_id = s.id
            WHERE s.application_id = :applicationId
              AND (c.id IS NULL OR c.status = 'APPROVED')
            """;

    private static final String SELECT_APPLICABLE = """
            SELECT s.id, s.application_id, s.offer_id, s.platform_name, s.gpu_model_name, s.gpu_count,
                   s.configuration, s.rental_duration_hours, s.currency, s.billing_mode, s.unit_price,
                   s.fixed_fee, s.billing_quantity, s.mandatory_fee, s.source_url, s.verified_at,
                   s.requested_amount, s.revision, s.estimated_total_cost, s.known_cost, s.pending_items,
                   s.recorded_at
            """ + APPLICABLE_CONDITION + " ORDER BY s.revision DESC LIMIT 1";

    private static final String SELECT_BY_ID = """
            SELECT id, application_id, offer_id, platform_name, gpu_model_name, gpu_count, configuration,
                   rental_duration_hours, currency, billing_mode, unit_price, fixed_fee, billing_quantity,
                   mandatory_fee, source_url, verified_at, requested_amount, revision,
                   estimated_total_cost, known_cost, pending_items, recorded_at
            FROM application_snapshot
            WHERE id = :snapshotId
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ApplicationSnapshotRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 写入一版快照并取回编号。
     *
     * @return 快照主键
     */
    public long insert(ApplicationSnapshot snapshot) {
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
                INSERT INTO application_snapshot
                    (application_id, offer_id, platform_name, gpu_model_name, gpu_count, configuration,
                     rental_duration_hours, currency, billing_mode, unit_price, fixed_fee, billing_quantity,
                     mandatory_fee, source_url, verified_at, requested_amount, revision,
                     estimated_total_cost, known_cost, pending_items, recorded_at)
                VALUES
                    (:applicationId, :offerId, :platformName, :gpuModelName, :gpuCount, :configuration,
                     :rentalDurationHours, :currency, :billingMode, :unitPrice, :fixedFee, :billingQuantity,
                     :mandatoryFee, :sourceUrl, :verifiedAt, :requestedAmount, :revision,
                     :estimatedTotalCost, :knownCost, :pendingItems, :recordedAt)
                """, parameterSource(snapshot), keyHolder);
        return keyHolder.getKey().longValue();
    }

    /**
     * 取该申请的适用快照：未被任何申请变更引用、或其变更已批准的最新一版。
     *
     * <p>方案变更在提交时即写入新快照并经 {@code application_change.snapshot_id} 关联，
     * 但变更未批准前不得顶掉原快照（09 票验收标准 1）；因此不能简单取修订序号最大的一版，
     * 而要排除仍待审批、已拒绝或已取消的变更所关联的快照。尚无快照时返回空。
     */
    public Optional<ApplicationSnapshot> findApplicableByApplicationId(long applicationId) {
        List<ApplicationSnapshot> snapshots = jdbcTemplate.query(
                SELECT_APPLICABLE,
                new MapSqlParameterSource("applicationId", applicationId), this::mapSnapshot);
        return snapshots.stream().findFirst();
    }

    /**
     * 按编号读取一版快照，供变更决策按关联读取方案变更的方案和报价快照；编号不存在时返回空。
     */
    public Optional<ApplicationSnapshot> findById(long snapshotId) {
        List<ApplicationSnapshot> snapshots = jdbcTemplate.query(
                SELECT_BY_ID, new MapSqlParameterSource("snapshotId", snapshotId), this::mapSnapshot);
        return snapshots.stream().findFirst();
    }

    /**
     * 取该申请当前的修订序号上限；尚无快照时返回 0，供重提计算下一版序号。
     */
    public int findMaxRevision(long applicationId) {
        Integer maxRevision = jdbcTemplate.queryForObject(
                "SELECT MAX(revision) FROM application_snapshot WHERE application_id = :applicationId",
                new MapSqlParameterSource("applicationId", applicationId), Integer.class);
        return maxRevision == null ? 0 : maxRevision;
    }

    private MapSqlParameterSource parameterSource(ApplicationSnapshot snapshot) {
        return new MapSqlParameterSource()
                .addValue("applicationId", snapshot.getApplicationId())
                .addValue("offerId", snapshot.getOfferId())
                .addValue("platformName", snapshot.getPlatformName())
                .addValue("gpuModelName", snapshot.getGpuModelName())
                .addValue("gpuCount", snapshot.getGpuCount())
                .addValue("configuration", snapshot.getConfiguration())
                .addValue("rentalDurationHours", snapshot.getRentalDurationHours())
                .addValue("currency", snapshot.getCurrency())
                .addValue("billingMode", snapshot.getBillingMode())
                .addValue("unitPrice", snapshot.getUnitPrice())
                .addValue("fixedFee", snapshot.getFixedFee())
                .addValue("billingQuantity", snapshot.getBillingQuantity())
                .addValue("mandatoryFee", snapshot.getMandatoryFee())
                .addValue("sourceUrl", snapshot.getSourceUrl())
                .addValue("verifiedAt", snapshot.getVerifiedAt() == null ? null : Timestamp.from(snapshot.getVerifiedAt()))
                .addValue("requestedAmount", snapshot.getRequestedAmount())
                .addValue("revision", snapshot.getRevision())
                .addValue("estimatedTotalCost", snapshot.getEstimatedTotalCost())
                .addValue("knownCost", snapshot.getKnownCost())
                .addValue("pendingItems", snapshot.getPendingItems())
                .addValue("recordedAt", snapshot.getRecordedAt() == null ? null : Timestamp.from(snapshot.getRecordedAt()));
    }

    private ApplicationSnapshot mapSnapshot(ResultSet rs, int rowNum) throws SQLException {
        ApplicationSnapshot snapshot = new ApplicationSnapshot();
        snapshot.setId(rs.getLong("id"));
        snapshot.setApplicationId(rs.getLong("application_id"));
        snapshot.setOfferId(rs.getLong("offer_id"));
        snapshot.setPlatformName(rs.getString("platform_name"));
        snapshot.setGpuModelName(rs.getString("gpu_model_name"));
        snapshot.setGpuCount(rs.getInt("gpu_count"));
        snapshot.setConfiguration(rs.getString("configuration"));
        snapshot.setRentalDurationHours(rs.getBigDecimal("rental_duration_hours"));
        snapshot.setCurrency(rs.getString("currency"));
        snapshot.setBillingMode(rs.getString("billing_mode"));
        snapshot.setUnitPrice(rs.getBigDecimal("unit_price"));
        snapshot.setFixedFee(rs.getBigDecimal("fixed_fee"));
        snapshot.setBillingQuantity(rs.getBigDecimal("billing_quantity"));
        snapshot.setMandatoryFee(rs.getBigDecimal("mandatory_fee"));
        snapshot.setSourceUrl(rs.getString("source_url"));
        Timestamp verifiedAt = rs.getTimestamp("verified_at");
        snapshot.setVerifiedAt(verifiedAt == null ? null : verifiedAt.toInstant());
        snapshot.setRequestedAmount(rs.getBigDecimal("requested_amount"));
        snapshot.setRevision(rs.getInt("revision"));
        snapshot.setEstimatedTotalCost(rs.getBigDecimal("estimated_total_cost"));
        snapshot.setKnownCost(rs.getBigDecimal("known_cost"));
        snapshot.setPendingItems(rs.getString("pending_items"));
        Timestamp recordedAt = rs.getTimestamp("recorded_at");
        snapshot.setRecordedAt(recordedAt == null ? null : recordedAt.toInstant());
        return snapshot;
    }
}
