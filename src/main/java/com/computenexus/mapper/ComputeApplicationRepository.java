package com.computenexus.mapper;

import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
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
 * 算力申请仓储。
 *
 * <p>团队申请列表需要联查项目名称与申请人用户名并分页，详情需要同一组展示字段，
 * 因此使用显式 SQL 而不是派生的查询方法。
 *
 * <p>列表排序固定为记录时间倒序、同时间按编号倒序，使翻页结果稳定可复现。
 * 写入包含初次提交（进入待审批）与审批、退回、取消等状态流转；重提同时更新方案报价与金额。
 */
@Component
public class ComputeApplicationRepository {

    private static final String SELECT_WITH_DISPLAY_COLUMNS = """
            SELECT a.id, a.team_id, a.project_id, a.applicant_account_id, a.handler_account_id, a.offer_id,
                   a.requested_amount, a.approved_amount, a.currency, a.rental_duration_hours, a.status,
                   a.recorded_at,
                   p.name AS project_name,
                   acc.username AS applicant_username
            FROM compute_application a
            JOIN project p ON p.id = a.project_id
            JOIN account acc ON acc.id = a.applicant_account_id
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ComputeApplicationRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 按团队取一页申请，可再按项目、状态与申请人限定范围。
     *
     * @param applicantAccountId 非空时只取该账号提交的申请，为空时不限定申请人
     * @param limit              本页最多返回条数
     * @param offset             跳过的记录数，用 long 避免页码过大时溢出
     */
    public List<ComputeApplication> findTeamApplications(long teamId, Long projectId,
                                                         ComputeApplicationStatus status,
                                                         Long applicantAccountId, int limit, long offset) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        StringBuilder sql = new StringBuilder(SELECT_WITH_DISPLAY_COLUMNS)
                .append(filterClause(teamId, projectId, status, applicantAccountId, params))
                .append(" ORDER BY a.recorded_at DESC, a.id DESC LIMIT :limit OFFSET :offset");
        params.addValue("limit", limit);
        params.addValue("offset", offset);
        return jdbcTemplate.query(sql.toString(), params, this::mapApplication);
    }

    /**
     * 统计同一筛选条件下的申请总数，用于计算分页信息。
     */
    public long countTeamApplications(long teamId, Long projectId, ComputeApplicationStatus status,
                                      Long applicantAccountId) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String sql = "SELECT COUNT(*) FROM compute_application a"
                + filterClause(teamId, projectId, status, applicantAccountId, params);
        Long total = jdbcTemplate.queryForObject(sql, params, Long.class);
        return total == null ? 0L : total;
    }

    /**
     * 按编号读取单笔申请；编号不存在时返回空。
     */
    public Optional<ComputeApplication> findById(long applicationId) {
        List<ComputeApplication> applications = jdbcTemplate.query(
                SELECT_WITH_DISPLAY_COLUMNS + " WHERE a.id = :applicationId",
                new MapSqlParameterSource("applicationId", applicationId), this::mapApplication);
        return applications.stream().findFirst();
    }

    /**
     * 写入一笔新申请并取回编号。状态、币种与记录时间由调用者按提交口径确定，不设默认值。
     *
     * @return 申请主键
     */
    public long insert(ComputeApplication application) {
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
                INSERT INTO compute_application
                    (team_id, project_id, applicant_account_id, handler_account_id, offer_id,
                     requested_amount, approved_amount, currency, rental_duration_hours, status, recorded_at)
                VALUES
                    (:teamId, :projectId, :applicantAccountId, :handlerAccountId, :offerId,
                     :requestedAmount, :approvedAmount, :currency, :rentalDurationHours, :status, :recordedAt)
                """, new MapSqlParameterSource()
                .addValue("teamId", application.getTeamId())
                .addValue("projectId", application.getProjectId())
                .addValue("applicantAccountId", application.getApplicantAccountId())
                .addValue("handlerAccountId", application.getHandlerAccountId())
                .addValue("offerId", application.getOfferId())
                .addValue("requestedAmount", application.getRequestedAmount())
                .addValue("approvedAmount", application.getApprovedAmount())
                .addValue("currency", application.getCurrency())
                .addValue("rentalDurationHours", application.getRentalDurationHours())
                .addValue("status", application.getStatus() == null ? null : application.getStatus().name())
                .addValue("recordedAt", application.getRecordedAt() == null
                        ? null : Timestamp.from(application.getRecordedAt())), keyHolder);
        return keyHolder.getKey().longValue();
    }

    /**
     * 把申请从期望状态流转到目标状态：只有当前状态仍等于期望状态时才写入，
     * 影响行数为 0 表示状态已在并发中被其他事务改变或已是别的状态。
     *
     * <p>审批、退回、取消等动作共用这一条流转语句，使终态（已拒绝、已取消、已结算）
     * 不能被再次流转由数据库谓词保证，而不只依赖读取时的检查。
     *
     * @return 实际写入的行数；为 0 时调用方应按状态冲突拒绝
     */
    public int updateStatusIfCurrent(long applicationId, ComputeApplicationStatus expected,
                                     ComputeApplicationStatus target) {
        return jdbcTemplate.update("""
                UPDATE compute_application
                SET status = :target
                WHERE id = :applicationId AND status = :expected
                """, new MapSqlParameterSource()
                .addValue("applicationId", applicationId)
                .addValue("expected", expected.name())
                .addValue("target", target.name()));
    }

    /**
     * 重提时把申请从期望状态流转到目标状态，同时更新方案、申请金额与租用时长：
     * 只有当前状态仍等于期望状态时才写入，影响行数为 0 表示状态已在并发中被其他事务改变。
     *
     * <p>编号、项目、申请人、经办人、币种、批准金额与记录时间不在更新列内：重提沿用原申请，
     * 只替换本次提交的方案报价与金额（规格 2.1「更新并再次提交原申请」）。
     *
     * @return 实际写入的行数；为 0 时调用方应按状态冲突拒绝
     */
    public int updateOfferAndStatusIfCurrent(long applicationId, long offerId, BigDecimal requestedAmount,
                                             BigDecimal rentalDurationHours, ComputeApplicationStatus expected,
                                             ComputeApplicationStatus target) {
        return jdbcTemplate.update("""
                UPDATE compute_application
                SET offer_id = :offerId,
                    requested_amount = :requestedAmount,
                    rental_duration_hours = :rentalDurationHours,
                    status = :target
                WHERE id = :applicationId AND status = :expected
                """, new MapSqlParameterSource()
                .addValue("applicationId", applicationId)
                .addValue("offerId", offerId)
                .addValue("requestedAmount", requestedAmount)
                .addValue("rentalDurationHours", rentalDurationHours)
                .addValue("expected", expected.name())
                .addValue("target", target.name()));
    }

    /**
     * 批准：仅在申请仍待审批且申请金额与预算校验使用的金额一致时写入批准状态与金额。
     * 重提改动申请金额或另一审批先改变状态时不会写入；调用方在同一事务内完成预算占用与流水。
     *
     * @return 实际写入的行数；为 0 时调用方应按状态冲突拒绝
     */
    public int approveIfPending(long applicationId, BigDecimal approvedAmount) {
        return jdbcTemplate.update("""
                UPDATE compute_application
                SET status = :target, approved_amount = :approvedAmount
                WHERE id = :applicationId AND status = :expected AND requested_amount = :approvedAmount
                """, new MapSqlParameterSource()
                .addValue("applicationId", applicationId)
                .addValue("expected", ComputeApplicationStatus.PENDING_APPROVAL.name())
                .addValue("target", ComputeApplicationStatus.APPROVED.name())
                .addValue("approvedAmount", approvedAmount));
    }

    /**
     * 追加预算批准：在仍可追加的状态下把批准金额增加本次差额，状态本身不变。
     *
     * <p>谓词限定为已批准或待费用确认（规格 2.2 允许追加的两个状态），已取消与已结算因此
     * 不会被补记额度；影响行数为 0 表示申请在等待预算锁期间改变了状态。
     *
     * @return 实际写入的行数；为 0 时调用方应按状态冲突拒绝
     */
    public int increaseApprovedAmount(long applicationId, BigDecimal supplementalAmount) {
        return jdbcTemplate.update("""
                UPDATE compute_application
                SET approved_amount = approved_amount + :supplementalAmount
                WHERE id = :applicationId AND status IN (:approvedStatus, :pendingExpenseStatus)
                """, new MapSqlParameterSource()
                .addValue("applicationId", applicationId)
                .addValue("supplementalAmount", supplementalAmount)
                .addValue("approvedStatus", ComputeApplicationStatus.APPROVED.name())
                .addValue("pendingExpenseStatus", ComputeApplicationStatus.PENDING_EXPENSE_CONFIRMATION.name()));
    }

    private String filterClause(long teamId, Long projectId, ComputeApplicationStatus status,
                                Long applicantAccountId, MapSqlParameterSource params) {
        StringBuilder clause = new StringBuilder(" WHERE a.team_id = :teamId");
        params.addValue("teamId", teamId);
        if (projectId != null) {
            clause.append(" AND a.project_id = :projectId");
            params.addValue("projectId", projectId);
        }
        if (status != null) {
            clause.append(" AND a.status = :status");
            params.addValue("status", status.name());
        }
        if (applicantAccountId != null) {
            clause.append(" AND a.applicant_account_id = :applicantAccountId");
            params.addValue("applicantAccountId", applicantAccountId);
        }
        return clause.toString();
    }

    private ComputeApplication mapApplication(ResultSet rs, int rowNum) throws SQLException {
        ComputeApplication application = new ComputeApplication();
        application.setId(rs.getLong("id"));
        application.setTeamId(rs.getLong("team_id"));
        application.setProjectId(rs.getLong("project_id"));
        application.setApplicantAccountId(rs.getLong("applicant_account_id"));
        application.setHandlerAccountId(rs.getLong("handler_account_id"));
        application.setOfferId(rs.getLong("offer_id"));
        application.setRequestedAmount(rs.getBigDecimal("requested_amount"));
        application.setApprovedAmount(rs.getBigDecimal("approved_amount"));
        application.setCurrency(rs.getString("currency"));
        application.setRentalDurationHours(rs.getBigDecimal("rental_duration_hours"));
        application.setStatus(ComputeApplicationStatus.valueOf(rs.getString("status")));
        Timestamp recordedAt = rs.getTimestamp("recorded_at");
        application.setRecordedAt(recordedAt == null ? null : recordedAt.toInstant());
        application.setProjectName(rs.getString("project_name"));
        application.setApplicantUsername(rs.getString("applicant_username"));
        return application;
    }
}
