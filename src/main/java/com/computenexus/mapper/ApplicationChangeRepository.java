package com.computenexus.mapper;

import com.computenexus.domain.ApplicationChange;
import com.computenexus.domain.ApplicationChangeStatus;
import com.computenexus.domain.ApplicationChangeType;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * 申请变更仓储：追加预算审批与随后的方案变更共用的读写入口。
 *
 * <p>写入时按状态落 {@code pending_application_id}：待审批写所属申请编号，其余为空。
 * 该列上的唯一约束保证同一申请至多一项待审批变更，并发提交的第二项由库层拒绝，
 * 调用方按 {@code DuplicateKeyException} 转成 409 {@code CHANGE_PENDING}。
 *
 * <p>状态流转用数据库谓词 {@code status = 'PENDING_APPROVAL'}，并在同一语句里清空待审批名额，
 * 使重复处理与并发处理都不会写入第二次。
 */
@Component
public class ApplicationChangeRepository {

    private static final String SELECT_COLUMNS = """
            SELECT id, application_id, change_type, snapshot_id, supplemental_amount,
                   reason, status, recorded_at
            FROM application_change
            """;

    private static final RowMapper<ApplicationChange> CHANGE_MAPPER = (rs, rowNum) -> mapChange(rs);

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ApplicationChangeRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 写入一项申请变更并取回编号。
     *
     * @return 申请变更主键
     */
    public long insert(ApplicationChange change) {
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        boolean pending = change.getStatus() == ApplicationChangeStatus.PENDING_APPROVAL;
        jdbcTemplate.update("""
                INSERT INTO application_change
                    (application_id, change_type, snapshot_id, supplemental_amount, reason,
                     status, pending_application_id, recorded_at)
                VALUES
                    (:applicationId, :changeType, :snapshotId, :supplementalAmount, :reason,
                     :status, :pendingApplicationId, :recordedAt)
                """, new MapSqlParameterSource()
                .addValue("applicationId", change.getApplicationId())
                .addValue("changeType", change.getChangeType() == null ? null : change.getChangeType().name())
                .addValue("snapshotId", change.getSnapshotId())
                .addValue("supplementalAmount", change.getSupplementalAmount())
                .addValue("reason", change.getReason())
                .addValue("status", change.getStatus() == null ? null : change.getStatus().name())
                // 待审批名额：只有待审批占用，离开待审批时为空（与 V19 的 CHECK 一致）。
                .addValue("pendingApplicationId", pending ? change.getApplicationId() : null)
                .addValue("recordedAt", change.getRecordedAt() == null
                        ? null : Timestamp.from(change.getRecordedAt())), keyHolder);
        return keyHolder.getKey().longValue();
    }

    /**
     * 按编号读取一项变更；编号不存在时返回空。
     */
    public Optional<ApplicationChange> findById(long changeId) {
        List<ApplicationChange> changes = jdbcTemplate.query(
                SELECT_COLUMNS + " WHERE id = :changeId",
                new MapSqlParameterSource("changeId", changeId), CHANGE_MAPPER);
        return changes.stream().findFirst();
    }

    /**
     * 按申请与变更编号读取：变更不属于该申请时返回空，避免用别的申请的编号处理本次变更。
     */
    public Optional<ApplicationChange> findByIdAndApplicationId(long changeId, long applicationId) {
        List<ApplicationChange> changes = jdbcTemplate.query(
                SELECT_COLUMNS + " WHERE id = :changeId AND application_id = :applicationId",
                new MapSqlParameterSource()
                        .addValue("changeId", changeId)
                        .addValue("applicationId", applicationId), CHANGE_MAPPER);
        return changes.stream().findFirst();
    }

    /**
     * 取该申请的全部变更：按记录时间与编号升序呈现提交历史。
     */
    public List<ApplicationChange> findByApplicationId(long applicationId) {
        return jdbcTemplate.query(
                SELECT_COLUMNS + " WHERE application_id = :applicationId ORDER BY recorded_at, id",
                new MapSqlParameterSource("applicationId", applicationId), CHANGE_MAPPER);
    }

    /**
     * 该申请是否已有待审批变更（规格第 4 节的 {@code CHANGE_PENDING} 判定）。
     */
    public boolean existsPendingByApplicationId(long applicationId) {
        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM application_change
                WHERE application_id = :applicationId AND status = :status
                """, new MapSqlParameterSource()
                .addValue("applicationId", applicationId)
                .addValue("status", ApplicationChangeStatus.PENDING_APPROVAL.name()), Long.class);
        return count != null && count > 0;
    }

    /**
     * 把变更从待审批流转到目标状态，并在同一语句里释放待审批名额。
     *
     * <p>影响行数为 0 表示变更已在并发中被处理或已不是待审批，调用方应按状态冲突拒绝。
     *
     * @return 实际写入的行数
     */
    public int decideIfPending(long changeId, ApplicationChangeStatus target) {
        return jdbcTemplate.update("""
                UPDATE application_change
                SET status = :target, pending_application_id = NULL
                WHERE id = :changeId AND status = :expected
                """, new MapSqlParameterSource()
                .addValue("changeId", changeId)
                .addValue("expected", ApplicationChangeStatus.PENDING_APPROVAL.name())
                .addValue("target", target.name()));
    }

    private static ApplicationChange mapChange(ResultSet rs) throws SQLException {
        ApplicationChange change = new ApplicationChange();
        change.setId(rs.getLong("id"));
        change.setApplicationId(rs.getLong("application_id"));
        change.setChangeType(ApplicationChangeType.valueOf(rs.getString("change_type")));
        long snapshotId = rs.getLong("snapshot_id");
        change.setSnapshotId(rs.wasNull() ? null : snapshotId);
        change.setSupplementalAmount(rs.getBigDecimal("supplemental_amount"));
        change.setReason(rs.getString("reason"));
        change.setStatus(ApplicationChangeStatus.valueOf(rs.getString("status")));
        Timestamp recordedAt = rs.getTimestamp("recorded_at");
        change.setRecordedAt(recordedAt == null ? null : recordedAt.toInstant());
        return change;
    }
}
