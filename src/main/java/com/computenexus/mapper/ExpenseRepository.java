package com.computenexus.mapper;

import com.computenexus.domain.Expense;
import com.computenexus.domain.ExpenseEvidence;
import com.computenexus.domain.ExpenseStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * 费用登记只读仓储。
 *
 * <p>读取边界需要所属团队与申请人，展示需要登记人用户名与模拟业务数据标记，
 * 因此使用联查算力申请、账号与团队的显式 SQL，而不是派生查询。
 * 写入（登记、重提、确认、更正）留给随后的票。
 *
 * <p>凭证按编号升序返回，使同一份登记的多张凭证顺序稳定可复现。
 */
@Component
public class ExpenseRepository {

    private static final String SELECT_WITH_SCOPE_AND_DISPLAY_COLUMNS = """
            SELECT e.id, e.application_id, e.registrar_account_id, e.currency, e.actual_amount, e.status,
                   e.recorded_at,
                   a.team_id,
                   a.applicant_account_id,
                   acc.username AS registrar_username,
                   t.simulated_business_data
            FROM expense e
            JOIN compute_application a ON a.id = e.application_id
            JOIN account acc ON acc.id = e.registrar_account_id
            JOIN team t ON t.id = a.team_id
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ExpenseRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 按费用登记编号读取；编号不存在时返回空。
     */
    public Optional<Expense> findById(long expenseId) {
        return findOne(SELECT_WITH_SCOPE_AND_DISPLAY_COLUMNS + " WHERE e.id = :expenseId",
                new MapSqlParameterSource("expenseId", expenseId));
    }

    /**
     * 按算力申请编号读取其费用登记；该申请尚无登记时返回空。
     */
    public Optional<Expense> findByApplicationId(long applicationId) {
        return findOne(SELECT_WITH_SCOPE_AND_DISPLAY_COLUMNS + " WHERE e.application_id = :applicationId",
                new MapSqlParameterSource("applicationId", applicationId));
    }

    /**
     * 按登记顺序读取一份费用登记下的全部凭证。
     */
    public List<ExpenseEvidence> findEvidencesByExpenseId(long expenseId) {
        return jdbcTemplate.query("""
                SELECT id, expense_id, evidence_url, recorded_at
                FROM expense_evidence
                WHERE expense_id = :expenseId
                ORDER BY id
                """, new MapSqlParameterSource("expenseId", expenseId), this::mapEvidence);
    }

    private Optional<Expense> findOne(String sql, MapSqlParameterSource params) {
        return jdbcTemplate.query(sql, params, this::mapExpense).stream().findFirst();
    }

    private Expense mapExpense(ResultSet rs, int rowNum) throws SQLException {
        Expense expense = new Expense();
        expense.setId(rs.getLong("id"));
        expense.setApplicationId(rs.getLong("application_id"));
        expense.setRegistrarAccountId(rs.getLong("registrar_account_id"));
        expense.setCurrency(rs.getString("currency"));
        expense.setActualAmount(rs.getBigDecimal("actual_amount"));
        expense.setStatus(ExpenseStatus.valueOf(rs.getString("status")));
        Timestamp recordedAt = rs.getTimestamp("recorded_at");
        expense.setRecordedAt(recordedAt == null ? null : recordedAt.toInstant());
        expense.setTeamId(rs.getLong("team_id"));
        expense.setApplicantAccountId(rs.getLong("applicant_account_id"));
        expense.setRegistrarUsername(rs.getString("registrar_username"));
        expense.setSimulatedBusinessData(rs.getBoolean("simulated_business_data"));
        return expense;
    }

    private ExpenseEvidence mapEvidence(ResultSet rs, int rowNum) throws SQLException {
        ExpenseEvidence evidence = new ExpenseEvidence();
        evidence.setId(rs.getLong("id"));
        evidence.setExpenseId(rs.getLong("expense_id"));
        evidence.setEvidenceUrl(rs.getString("evidence_url"));
        Timestamp recordedAt = rs.getTimestamp("recorded_at");
        evidence.setRecordedAt(recordedAt == null ? null : recordedAt.toInstant());
        return evidence;
    }
}
