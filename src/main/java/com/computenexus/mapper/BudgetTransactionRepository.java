package com.computenexus.mapper;

import com.computenexus.domain.BudgetChangeType;
import com.computenexus.domain.BudgetObject;
import com.computenexus.domain.BudgetTransaction;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;

/**
 * 预算流水仓储：按一次预算变动写入团队与项目两行，并按团队分页回查。
 *
 * <p>写入后不再更新；{@code (operation_no, budget_object)} 由表上的唯一约束保证
 * 同一变动不会重复记账。
 *
 * <p>回查排序固定为记录时间倒序、同时间按编号倒序，与 V16 的
 * {@code idx_budget_transaction_team_recorded} 一致，使翻页结果稳定可复现。
 */
@Component
public class BudgetTransactionRepository {

    private static final String SELECT_COLUMNS = """
            SELECT t.id, t.operation_no, t.team_id, t.project_id, t.compute_application_id,
                   t.expense_id, t.expense_correction_id, t.budget_object, t.change_type,
                   t.amount_before, t.amount_after, t.recorded_at, COALESCE(a.currency, b.currency) AS currency
            FROM budget_transaction t
            LEFT JOIN compute_application a ON a.id = t.compute_application_id
            LEFT JOIN team_budget b ON b.team_id = t.team_id
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public BudgetTransactionRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 写入一条预算流水并取回编号。
     *
     * @return 预算流水主键
     */
    public long insert(BudgetTransaction transaction) {
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
                INSERT INTO budget_transaction
                    (operation_no, team_id, project_id, compute_application_id, expense_id, expense_correction_id, budget_object,
                     change_type, amount_before, amount_after, recorded_at)
                VALUES
                    (:operationNo, :teamId, :projectId, :computeApplicationId, :expenseId, :expenseCorrectionId, :budgetObject,
                     :changeType, :amountBefore, :amountAfter, :recordedAt)
                """, new MapSqlParameterSource()
                .addValue("operationNo", transaction.getOperationNumber())
                .addValue("teamId", transaction.getTeamId())
                .addValue("projectId", transaction.getProjectId())
                .addValue("computeApplicationId", transaction.getComputeApplicationId())
                .addValue("expenseId", transaction.getExpenseId())
                .addValue("expenseCorrectionId", transaction.getExpenseCorrectionId())
                .addValue("budgetObject", transaction.getBudgetObject() == null
                        ? null : transaction.getBudgetObject().name())
                .addValue("changeType", transaction.getChangeType() == null
                        ? null : transaction.getChangeType().name())
                .addValue("amountBefore", transaction.getAmountBefore())
                .addValue("amountAfter", transaction.getAmountAfter())
                    .addValue("recordedAt", transaction.getRecordedAt() == null
                            ? null : Timestamp.from(transaction.getRecordedAt())), keyHolder);
        return keyHolder.getKey().longValue();
    }

    /**
     * 按团队取一页预算流水，可再按项目或触发的算力申请限定范围。
     *
     * <p>团队范围始终生效：筛选值即使属于其他团队也只得到空页，不会读出别人团队的流水。
     *
     * @param projectId            非空时只取该项目的流水，为空时不限定项目
     * @param computeApplicationId 非空时只取该申请触发的流水，为空时不限定申请
     * @param limit                本页最多返回条数
     * @param offset               跳过的记录数，用 long 避免页码过大时溢出
     */
    public List<BudgetTransaction> findTeamTransactions(long teamId, Long projectId, Long computeApplicationId,
                                                        int limit, long offset) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        StringBuilder sql = new StringBuilder(SELECT_COLUMNS)
                .append(filterClause(teamId, projectId, computeApplicationId, params))
                .append(" ORDER BY t.recorded_at DESC, t.id DESC LIMIT :limit OFFSET :offset");
        params.addValue("limit", limit);
        params.addValue("offset", offset);
        return jdbcTemplate.query(sql.toString(), params, this::mapTransaction);
    }

    /**
     * 统计同一筛选条件下的流水总数，用于计算分页信息。
     */
    public long countTeamTransactions(long teamId, Long projectId, Long computeApplicationId) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String sql = "SELECT COUNT(*) FROM budget_transaction t"
                + filterClause(teamId, projectId, computeApplicationId, params);
        Long total = jdbcTemplate.queryForObject(sql, params, Long.class);
        return total == null ? 0L : total;
    }

    /**
     * 按算力申请读取其全部预算流水，按记录时间与编号升序。
     *
     * <p>租借记录详情按发生顺序回查同一笔申请的占用、结算与更正，因此不设分页：一笔申请的流水
     * 条数由它经历的业务动作决定（占用、取消释放、结算、更正各成对写入），截断会让账目缺行。
     * 团队范围始终生效，路径团队不符时得到空列表。
     */
    public List<BudgetTransaction> findByComputeApplicationId(long teamId, long computeApplicationId) {
        return jdbcTemplate.query(SELECT_COLUMNS
                        + " WHERE t.team_id = :teamId AND t.compute_application_id = :computeApplicationId"
                        + " ORDER BY t.recorded_at, t.id",
                new MapSqlParameterSource()
                        .addValue("teamId", teamId)
                        .addValue("computeApplicationId", computeApplicationId),
                this::mapTransaction);
    }

    /**
     * 按操作编号读取该次变动的全部流水，按写入顺序返回团队行在前、项目行在后。
     *
     * <p>同一操作编号的两行由 {@code (operation_no, budget_object)} 唯一约束限定为至多两行；
     * 费用确认按同一操作编号重放原结果时用它取回原始流水关联，不重新写入。
     */
    public List<BudgetTransaction> findByOperationNumber(String operationNumber) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE t.operation_no = :operationNumber ORDER BY t.id",
                new MapSqlParameterSource("operationNumber", operationNumber), this::mapTransaction);
    }

    private String filterClause(long teamId, Long projectId, Long computeApplicationId,
                                MapSqlParameterSource params) {
        StringBuilder clause = new StringBuilder(" WHERE t.team_id = :teamId");
        params.addValue("teamId", teamId);
        if (projectId != null) {
            clause.append(" AND t.project_id = :projectId");
            params.addValue("projectId", projectId);
        }
        if (computeApplicationId != null) {
            clause.append(" AND t.compute_application_id = :computeApplicationId");
            params.addValue("computeApplicationId", computeApplicationId);
        }
        return clause.toString();
    }

    private BudgetTransaction mapTransaction(ResultSet rs, int rowNum) throws SQLException {
        BudgetTransaction transaction = new BudgetTransaction();
        transaction.setId(rs.getLong("id"));
        transaction.setOperationNumber(rs.getString("operation_no"));
        transaction.setTeamId(rs.getLong("team_id"));
        transaction.setProjectId(rs.getLong("project_id"));
        long computeApplicationId = rs.getLong("compute_application_id");
        transaction.setComputeApplicationId(rs.wasNull() ? null : computeApplicationId);
        long expenseId = rs.getLong("expense_id");
        transaction.setExpenseId(rs.wasNull() ? null : expenseId);
        long expenseCorrectionId = rs.getLong("expense_correction_id");
        transaction.setExpenseCorrectionId(rs.wasNull() ? null : expenseCorrectionId);
        transaction.setBudgetObject(BudgetObject.valueOf(rs.getString("budget_object")));
        transaction.setChangeType(BudgetChangeType.valueOf(rs.getString("change_type")));
        transaction.setCurrency(rs.getString("currency"));
        transaction.setAmountBefore(rs.getBigDecimal("amount_before"));
        transaction.setAmountAfter(rs.getBigDecimal("amount_after"));
        Timestamp recordedAt = rs.getTimestamp("recorded_at");
        transaction.setRecordedAt(recordedAt == null ? null : recordedAt.toInstant());
        return transaction;
    }
}
