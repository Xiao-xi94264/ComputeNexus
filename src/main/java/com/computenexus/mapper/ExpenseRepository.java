package com.computenexus.mapper;

import com.computenexus.domain.Expense;
import com.computenexus.domain.ExpenseEvidence;
import com.computenexus.domain.ExpenseItem;
import com.computenexus.domain.ExpenseStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 费用登记仓储：登记、费用明细与费用凭证三张表的读写。
 *
 * <p>读取边界需要所属团队与申请人，展示需要登记人用户名与模拟业务数据标记，
 * 因此使用联查算力申请、账号与团队的显式 SQL，而不是派生查询。
 * 写入覆盖登记主路径（一份登记、若干明细与凭证）与确认结算（状态、确认人、操作编号、
 * 确认时间与释放额度）；退回重提与更正由随后的票在同一套表上追加。
 *
 * <p>明细与凭证都按编号升序返回，使同一份登记的多项费用与多张凭证顺序稳定可复现。
 */
@Component
public class ExpenseRepository {

    private static final String SELECT_WITH_SCOPE_AND_DISPLAY_COLUMNS = """
            SELECT e.id, e.application_id, e.registrar_account_id, e.currency, e.actual_amount, e.status,
                   e.original_registrar_account_id,
                   e.return_reason, e.confirmed_by_account_id, e.operation_no, e.confirmed_at, e.released_amount,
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

    /** 批量读取一页申请的费用登记状态，每笔申请至多有一份费用登记。 */
    public Map<Long, ExpenseStatus> findStatusesByApplicationIds(List<Long> applicationIds) {
        if (applicationIds.isEmpty()) {
            return Map.of();
        }
        return jdbcTemplate.query("""
                SELECT application_id, status
                FROM expense
                WHERE application_id IN (:applicationIds)
                """, new MapSqlParameterSource("applicationIds", applicationIds), rs -> {
            Map<Long, ExpenseStatus> statuses = new HashMap<>();
            while (rs.next()) {
                statuses.put(rs.getLong("application_id"), ExpenseStatus.valueOf(rs.getString("status")));
            }
            return statuses;
        });
    }

    /**
     * 按登记顺序读取一份费用登记下的全部费用明细。
     */
    public List<ExpenseItem> findItemsByExpenseId(long expenseId) {
        return jdbcTemplate.query("""
                SELECT id, expense_id, name, amount
                FROM expense_item
                WHERE expense_id = :expenseId
                ORDER BY id
                """, new MapSqlParameterSource("expenseId", expenseId), this::mapItem);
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

    /**
     * 该算力申请是否已有费用登记。
     *
     * <p>登记入口在写入前用它给出 409 {@code EXPENSE_EXISTS}；并发写入仍由
     * {@code uk_expense_application} 唯一约束兜底。
     */
    public boolean existsByApplicationId(long applicationId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM expense WHERE application_id = :applicationId",
                new MapSqlParameterSource("applicationId", applicationId), Long.class);
        return count != null && count > 0;
    }

    /**
     * 写入一份费用登记并取回编号。
     *
     * <p>币种、状态与记录时间由调用者按登记口径确定，不设默认值。
     * 同一申请已有登记时数据库唯一约束拒绝写入，调用方据此返回 {@code EXPENSE_EXISTS}。
     *
     * @return 费用登记主键
     */
    public long insert(Expense expense) {
        return insertReturningId("""
                INSERT INTO expense
                    (application_id, registrar_account_id, original_registrar_account_id,
                     currency, actual_amount, status, recorded_at)
                VALUES
                    (:applicationId, :registrarAccountId, :registrarAccountId,
                     :currency, :actualAmount, :status, :recordedAt)
                """, new MapSqlParameterSource()
                .addValue("applicationId", expense.getApplicationId())
                .addValue("registrarAccountId", expense.getRegistrarAccountId())
                .addValue("currency", expense.getCurrency())
                .addValue("actualAmount", expense.getActualAmount())
                .addValue("status", expense.getStatus() == null ? null : expense.getStatus().name())
                .addValue("recordedAt", expense.getRecordedAt() == null
                        ? null : Timestamp.from(expense.getRecordedAt())));
    }

    /**
     * 写入一条费用明细并取回编号。
     *
     * @return 费用明细主键
     */
    public long insertItem(ExpenseItem item) {
        return insertReturningId("""
                INSERT INTO expense_item (expense_id, name, amount)
                VALUES (:expenseId, :name, :amount)
                """, new MapSqlParameterSource()
                .addValue("expenseId", item.getExpenseId())
                .addValue("name", item.getName())
                .addValue("amount", item.getAmount()));
    }

    /**
     * 写入一张费用凭证并取回编号。
     *
     * @return 费用凭证主键
     */
    public long insertEvidence(ExpenseEvidence evidence) {
        return insertReturningId("""
                INSERT INTO expense_evidence (expense_id, evidence_url, recorded_at)
                VALUES (:expenseId, :evidenceUrl, :recordedAt)
                """, new MapSqlParameterSource()
                .addValue("expenseId", evidence.getExpenseId())
                .addValue("evidenceUrl", evidence.getEvidenceUrl())
                .addValue("recordedAt", evidence.getRecordedAt() == null
                        ? null : Timestamp.from(evidence.getRecordedAt())));
    }

    /**
     * 退回一份费用登记：只有仍待费用确认时写入待修改状态与退回原因。
     *
     * <p>状态谓词使「只有待费用确认的登记能被退回」由数据库保证：读取后到写入前被并发确认或
     * 退回时影响 0 行，调用方按状态冲突拒绝。退回不改动算力申请状态、两级预算与流水。
     *
     * @return 实际写入行数；为 0 时说明登记已不处于待费用确认
     */
    public int returnIfPendingConfirmation(long expenseId, String returnReason) {
        return jdbcTemplate.update("""
                UPDATE expense
                SET status = :pendingRevisionStatus,
                    return_reason = :returnReason
                WHERE id = :expenseId AND status = :pendingStatus
                """, new MapSqlParameterSource()
                .addValue("expenseId", expenseId)
                .addValue("pendingRevisionStatus", ExpenseStatus.PENDING_REVISION.name())
                .addValue("returnReason", returnReason)
                .addValue("pendingStatus", ExpenseStatus.PENDING_EXPENSE_CONFIRMATION.name()));
    }

    /**
     * 重提一份费用登记：只有仍待修改时写回待费用确认状态、新的登记人与实际费用。
     *
     * <p>状态谓词拦住并发重提或确认：读取后到写入前状态改变时影响 0 行，调用方按状态冲突拒绝。
     * 退回原因不在更新列内：重提保留退回记录（规格第 2 节），登记编号同样不变。
     *
     * @return 实际写入行数；为 0 时说明登记已不处于待修改
     */
    public int resubmitIfPendingRevision(long expenseId, long registrarAccountId, BigDecimal actualAmount) {
        return jdbcTemplate.update("""
                UPDATE expense
                SET status = :pendingStatus,
                    registrar_account_id = :registrarAccountId,
                    actual_amount = :actualAmount
                WHERE id = :expenseId AND status = :pendingRevisionStatus
                """, new MapSqlParameterSource()
                .addValue("expenseId", expenseId)
                .addValue("pendingStatus", ExpenseStatus.PENDING_EXPENSE_CONFIRMATION.name())
                .addValue("registrarAccountId", registrarAccountId)
                .addValue("actualAmount", actualAmount)
                .addValue("pendingRevisionStatus", ExpenseStatus.PENDING_REVISION.name()));
    }

    /**
     * 删除一份费用登记下的全部费用明细，供重提时整体替换。
     */
    public void deleteItemsByExpenseId(long expenseId) {
        jdbcTemplate.update("DELETE FROM expense_item WHERE expense_id = :expenseId",
                new MapSqlParameterSource("expenseId", expenseId));
    }

    /**
     * 删除一份费用登记下的全部费用凭证，供重提时整体替换。
     */
    public void deleteEvidencesByExpenseId(long expenseId) {
        jdbcTemplate.update("DELETE FROM expense_evidence WHERE expense_id = :expenseId",
                new MapSqlParameterSource("expenseId", expenseId));
    }

    /**
     * 结算一份费用登记：只有仍待费用确认时写入，同时落地确认人、结算操作编号、确认时间与释放额度。
     *
     * <p>状态谓词使「同一登记只结算一次」由数据库保证：读取后到写入前被另一请求结算时影响 0 行，
     * 调用方按同一操作编号重放原结果或按状态冲突拒绝。结算操作编号上的唯一约束兜底重复入账。
     *
     * @return 实际写入行数；为 0 时说明登记已被并发结算或已不处于待费用确认
     */
    public int settleIfPendingConfirmation(long expenseId, long confirmedByAccountId, String operationNumber,
                                          BigDecimal releasedAmount, Instant confirmedAt) {
        return jdbcTemplate.update("""
                UPDATE expense
                SET status = :settledStatus,
                    confirmed_by_account_id = :confirmedByAccountId,
                    operation_no = :operationNumber,
                    released_amount = :releasedAmount,
                    confirmed_at = :confirmedAt
                WHERE id = :expenseId AND status = :pendingStatus
                """, new MapSqlParameterSource()
                .addValue("expenseId", expenseId)
                .addValue("settledStatus", ExpenseStatus.SETTLED.name())
                .addValue("pendingStatus", ExpenseStatus.PENDING_EXPENSE_CONFIRMATION.name())
                .addValue("confirmedByAccountId", confirmedByAccountId)
                .addValue("operationNumber", operationNumber)
                .addValue("releasedAmount", releasedAmount)
                .addValue("confirmedAt", Timestamp.from(confirmedAt)));
    }

    /**
     * 写入一行并取回自增主键。三处写入共用同一段取键样板，避免逐份复制。
     */
    private long insertReturningId(String sql, MapSqlParameterSource params) {
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(sql, params, keyHolder);
        return keyHolder.getKey().longValue();
    }

    private Optional<Expense> findOne(String sql, MapSqlParameterSource params) {
        return jdbcTemplate.query(sql, params, this::mapExpense).stream().findFirst();
    }

    private Expense mapExpense(ResultSet rs, int rowNum) throws SQLException {
        Expense expense = new Expense();
        expense.setId(rs.getLong("id"));
        expense.setApplicationId(rs.getLong("application_id"));
        expense.setRegistrarAccountId(rs.getLong("registrar_account_id"));
        expense.setOriginalRegistrarAccountId(rs.getObject("original_registrar_account_id", Long.class));
        expense.setCurrency(rs.getString("currency"));
        expense.setActualAmount(rs.getBigDecimal("actual_amount"));
        expense.setStatus(ExpenseStatus.valueOf(rs.getString("status")));
        expense.setReturnReason(rs.getString("return_reason"));
        long confirmedByAccountId = rs.getLong("confirmed_by_account_id");
        expense.setConfirmedByAccountId(rs.wasNull() ? null : confirmedByAccountId);
        expense.setOperationNumber(rs.getString("operation_no"));
        Timestamp confirmedAt = rs.getTimestamp("confirmed_at");
        expense.setConfirmedAt(confirmedAt == null ? null : confirmedAt.toInstant());
        expense.setReleasedAmount(rs.getBigDecimal("released_amount"));
        Timestamp recordedAt = rs.getTimestamp("recorded_at");
        expense.setRecordedAt(recordedAt == null ? null : recordedAt.toInstant());
        expense.setTeamId(rs.getLong("team_id"));
        expense.setApplicantAccountId(rs.getLong("applicant_account_id"));
        expense.setRegistrarUsername(rs.getString("registrar_username"));
        expense.setSimulatedBusinessData(rs.getBoolean("simulated_business_data"));
        return expense;
    }

    private ExpenseItem mapItem(ResultSet rs, int rowNum) throws SQLException {
        ExpenseItem item = new ExpenseItem();
        item.setId(rs.getLong("id"));
        item.setExpenseId(rs.getLong("expense_id"));
        item.setName(rs.getString("name"));
        item.setAmount(rs.getBigDecimal("amount"));
        return item;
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
