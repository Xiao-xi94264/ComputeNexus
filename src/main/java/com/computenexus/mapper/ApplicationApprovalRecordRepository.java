package com.computenexus.mapper;

import com.computenexus.domain.ApplicationApprovalRecord;
import com.computenexus.domain.ApplicationDecisionAction;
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

/**
 * 审批记录仓储：批准、退回、拒绝、取消共用的操作历史读写。
 *
 * <p>写入需要取回主键供响应组装，读取按申请编号展开操作历史，因此使用显式 SQL。
 * 记录在写入后不再更新。
 */
@Component
public class ApplicationApprovalRecordRepository {

    private static final String SELECT_COLUMNS = """
            SELECT id, application_id, application_change_id, operation_no, action,
                   approver_account_id, owner_self_review, approved_amount, reason, recorded_at
            FROM approval_record
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ApplicationApprovalRecordRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 写入一条审批记录并取回编号。
     *
     * @return 审批记录主键
     */
    public long insert(ApplicationApprovalRecord record) {
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
                INSERT INTO approval_record
                    (application_id, application_change_id, operation_no, action, approver_account_id,
                     owner_self_review, approved_amount, reason, recorded_at)
                VALUES
                    (:applicationId, :applicationChangeId, :operationNo, :action, :approverAccountId,
                     :ownerSelfReview, :approvedAmount, :reason, :recordedAt)
                """, parameterSource(record), keyHolder);
        return keyHolder.getKey().longValue();
    }

    /**
     * 取该申请的全部审批记录：按记录时间与编号升序呈现操作历史。
     */
    public List<ApplicationApprovalRecord> findByApplicationId(long applicationId) {
        return jdbcTemplate.query(
                SELECT_COLUMNS + " WHERE application_id = :applicationId ORDER BY recorded_at, id",
                new MapSqlParameterSource("applicationId", applicationId), this::mapRecord);
    }

    private MapSqlParameterSource parameterSource(ApplicationApprovalRecord record) {
        return new MapSqlParameterSource()
                .addValue("applicationId", record.getApplicationId())
                .addValue("applicationChangeId", record.getApplicationChangeId())
                .addValue("operationNo", record.getOperationNumber())
                .addValue("action", record.getAction() == null ? null : record.getAction().name())
                .addValue("approverAccountId", record.getApproverAccountId())
                .addValue("ownerSelfReview", record.isOwnerSelfReview())
                .addValue("approvedAmount", record.getApprovedAmount())
                .addValue("reason", record.getReason())
                .addValue("recordedAt", record.getRecordedAt() == null
                        ? null : Timestamp.from(record.getRecordedAt()));
    }

    private ApplicationApprovalRecord mapRecord(ResultSet rs, int rowNum) throws SQLException {
        ApplicationApprovalRecord record = new ApplicationApprovalRecord();
        record.setId(rs.getLong("id"));
        record.setApplicationId(rs.getLong("application_id"));
        record.setApplicationChangeId(rs.getObject("application_change_id", Long.class));
        record.setOperationNumber(rs.getString("operation_no"));
        record.setAction(ApplicationDecisionAction.valueOf(rs.getString("action")));
        record.setApproverAccountId(rs.getLong("approver_account_id"));
        record.setOwnerSelfReview(rs.getBoolean("owner_self_review"));
        record.setApprovedAmount(rs.getBigDecimal("approved_amount"));
        record.setReason(rs.getString("reason"));
        Timestamp recordedAt = rs.getTimestamp("recorded_at");
        record.setRecordedAt(recordedAt == null ? null : recordedAt.toInstant());
        return record;
    }
}
