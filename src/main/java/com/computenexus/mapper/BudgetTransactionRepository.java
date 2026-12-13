package com.computenexus.mapper;

import com.computenexus.domain.BudgetTransaction;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;

/**
 * 预算流水仓储：按一次预算变动写入团队与项目两行。
 *
 * <p>写入后不再更新；{@code (operation_no, budget_object)} 由表上的唯一约束保证
 * 同一变动不会重复记账。
 */
@Component
public class BudgetTransactionRepository {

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
                    (operation_no, team_id, project_id, compute_application_id, budget_object,
                     change_type, amount_before, amount_after, recorded_at)
                VALUES
                    (:operationNo, :teamId, :projectId, :computeApplicationId, :budgetObject,
                     :changeType, :amountBefore, :amountAfter, :recordedAt)
                """, new MapSqlParameterSource()
                .addValue("operationNo", transaction.getOperationNumber())
                .addValue("teamId", transaction.getTeamId())
                .addValue("projectId", transaction.getProjectId())
                .addValue("computeApplicationId", transaction.getComputeApplicationId())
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
}
