package com.computenexus.mapper;

import com.computenexus.domain.ExpenseCorrection;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Component
public class ExpenseCorrectionRepository {

    private static final String SELECT_COLUMNS = """
            SELECT id, expense_id, operation_no, confirmed_by_account_id, amount_before, amount_after,
                   difference, reason, recorded_at
            FROM expense_correction
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ExpenseCorrectionRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public BigDecimal sumDifferences(long expenseId) {
        return jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(difference), 0) FROM expense_correction WHERE expense_id = :expenseId
                """, new MapSqlParameterSource("expenseId", expenseId), BigDecimal.class);
    }

    public List<ExpenseCorrection> findByExpenseId(long expenseId) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE expense_id = :expenseId ORDER BY id",
                new MapSqlParameterSource("expenseId", expenseId), this::mapCorrection);
    }

    public Optional<ExpenseCorrection> findByExpenseIdAndOperationNumber(long expenseId, String operationNumber) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE expense_id = :expenseId AND operation_no = :operationNumber",
                new MapSqlParameterSource("expenseId", expenseId).addValue("operationNumber", operationNumber),
                this::mapCorrection).stream().findFirst();
    }

    public ExpenseCorrection insert(long expenseId, String operationNumber, long confirmedByAccountId,
                                    BigDecimal amountBefore, BigDecimal amountAfter, BigDecimal difference,
                                    String reason, Instant recordedAt) {
        jdbcTemplate.update("""
                INSERT INTO expense_correction
                    (expense_id, operation_no, confirmed_by_account_id, amount_before, amount_after,
                     difference, reason, recorded_at)
                VALUES
                    (:expenseId, :operationNumber, :confirmedByAccountId, :amountBefore, :amountAfter,
                     :difference, :reason, :recordedAt)
                """, new MapSqlParameterSource("expenseId", expenseId)
                .addValue("operationNumber", operationNumber)
                .addValue("confirmedByAccountId", confirmedByAccountId)
                .addValue("amountBefore", amountBefore)
                .addValue("amountAfter", amountAfter)
                .addValue("difference", difference)
                .addValue("reason", reason)
                .addValue("recordedAt", Timestamp.from(recordedAt)));
        return findByExpenseIdAndOperationNumber(expenseId, operationNumber).orElseThrow();
    }

    private ExpenseCorrection mapCorrection(ResultSet rs, int rowNum) throws SQLException {
        return new ExpenseCorrection(rs.getLong("id"), rs.getLong("expense_id"), rs.getString("operation_no"),
                rs.getLong("confirmed_by_account_id"), rs.getBigDecimal("amount_before"),
                rs.getBigDecimal("amount_after"), rs.getBigDecimal("difference"), rs.getString("reason"),
                rs.getTimestamp("recorded_at").toInstant());
    }
}
