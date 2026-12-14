package com.computenexus.mapper;

import com.computenexus.domain.ProjectBudget;
import com.computenexus.domain.TeamBudget;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * 两级预算的余额写入：按固定顺序锁定团队与项目预算行，再同额占用、释放或计入已确认支出。
 *
 * <p>审批在读取余额、校验额度与写入占用之间必须没有其他事务插入，否则两个并发批准
 * 可能读到同一余额后同时占用（ADR 0017 舍弃的做法）。本类用 {@code SELECT ... FOR UPDATE}
 * 先锁定团队预算、再锁定项目预算：竞争同一团队额度的审批按此顺序等待前一事务结束，
 * 后到者读到的是前一笔提交后的最新余额。固定「团队先于项目」的顺序同时避免两笔审批
 * 交叉持锁（规格复核清单的团队额度先于项目额度）。费用确认的结算沿用同一顺序。
 *
 * <p>锁定与写入在同一事务内由调用方保证；占用增加额等于批准金额，团队与项目各记一次；
 * 结算时撤销该申请的剩余占用并计入实际费用，团队与项目各记一次。
 */
@Component
public class BudgetOccupationRepository {

    private static final RowMapper<TeamBudget> TEAM_BUDGET_MAPPER = (rs, rowNum) -> {
        TeamBudget budget = new TeamBudget();
        budget.setId(rs.getLong("id"));
        budget.setTeamId(rs.getLong("team_id"));
        budget.setCurrency(rs.getString("currency"));
        budget.setTotalBudget(rs.getBigDecimal("total_budget"));
        budget.setConfirmedExpense(rs.getBigDecimal("confirmed_expense"));
        budget.setOccupiedBudget(rs.getBigDecimal("occupied_budget"));
        return budget;
    };

    private static final RowMapper<ProjectBudget> PROJECT_BUDGET_MAPPER = (rs, rowNum) -> {
        ProjectBudget budget = new ProjectBudget();
        budget.setId(rs.getLong("id"));
        budget.setTeamId(rs.getLong("team_id"));
        budget.setProjectId(rs.getLong("project_id"));
        budget.setCurrency(rs.getString("currency"));
        budget.setProjectLimit(rs.getBigDecimal("project_limit"));
        budget.setConfirmedExpense(rs.getBigDecimal("confirmed_expense"));
        budget.setOccupiedBudget(rs.getBigDecimal("occupied_budget"));
        return budget;
    };

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public BudgetOccupationRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 锁定并读取团队预算，取得该团队当前的最新余额。
     *
     * <p>必须在事务内调用；锁持有到事务结束，竞争同一团队额度的审批在此等待。
     *
     * @return 团队预算；未配置时为空
     */
    public Optional<TeamBudget> lockTeamBudget(long teamId) {
        List<TeamBudget> budgets = jdbcTemplate.query("""
                SELECT id, team_id, currency, total_budget, confirmed_expense, occupied_budget
                FROM team_budget
                WHERE team_id = :teamId
                FOR UPDATE
                """, new MapSqlParameterSource("teamId", teamId), TEAM_BUDGET_MAPPER);
        return budgets.stream().findFirst();
    }

    /**
     * 锁定并读取项目预算。团队锁定之后调用，固定「团队先于项目」的加锁顺序。
     *
     * @return 项目预算；未配置时为空
     */
    public Optional<ProjectBudget> lockProjectBudget(long teamId, long projectId) {
        List<ProjectBudget> budgets = jdbcTemplate.query("""
                SELECT id, team_id, project_id, currency, project_limit, confirmed_expense, occupied_budget
                FROM project_budget
                WHERE team_id = :teamId AND project_id = :projectId
                FOR UPDATE
                """, new MapSqlParameterSource()
                .addValue("teamId", teamId)
                .addValue("projectId", projectId), PROJECT_BUDGET_MAPPER);
        return budgets.stream().findFirst();
    }

    /**
     * 同额增加团队已占用预算。
     *
     * @return 实际写入行数；调用方在行数为 0 时按失败处理
     */
    public int increaseTeamOccupied(long teamBudgetId, BigDecimal amount) {
        return jdbcTemplate.update("""
                UPDATE team_budget
                SET occupied_budget = occupied_budget + :amount
                WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("id", teamBudgetId)
                .addValue("amount", amount));
    }

    /**
     * 同额增加项目已占用预算。
     *
     * @return 实际写入行数；调用方在行数为 0 时按失败处理
     */
    public int increaseProjectOccupied(long projectBudgetId, BigDecimal amount) {
        return jdbcTemplate.update("""
                UPDATE project_budget
                SET occupied_budget = occupied_budget + :amount
                WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("id", projectBudgetId)
                .addValue("amount", amount));
    }

    /**
     * 同额减少团队已占用预算：取消已批准申请时释放该申请仍占用的额度。
     *
     * <p>加锁顺序与占用一致，先由调用方锁定团队预算再执行本语句。占用不足时语句仍会写入，
     * 因此调用方须在写入前用锁定读取的余额确认不低于释放金额。
     *
     * @return 实际写入行数；调用方在行数为 0 时按失败处理
     */
    public int decreaseTeamOccupied(long teamBudgetId, BigDecimal amount) {
        return jdbcTemplate.update("""
                UPDATE team_budget
                SET occupied_budget = occupied_budget - :amount
                WHERE id = :id AND occupied_budget >= :amount
                """, new MapSqlParameterSource()
                .addValue("id", teamBudgetId)
                .addValue("amount", amount));
    }

    /**
     * 同额减少项目已占用预算：与团队释放同事务、同操作编号。
     *
     * @return 实际写入行数；调用方在行数为 0 时按失败处理
     */
    public int decreaseProjectOccupied(long projectBudgetId, BigDecimal amount) {
        return jdbcTemplate.update("""
                UPDATE project_budget
                SET occupied_budget = occupied_budget - :amount
                WHERE id = :id AND occupied_budget >= :amount
                """, new MapSqlParameterSource()
                .addValue("id", projectBudgetId)
                .addValue("amount", amount));
    }

    /**
     * 调整团队已确认支出：结算计入实际费用，更正按带符号的差额调整。
     *
     * <p>与同一次结算的占用撤销、流水写入在同一事务内完成；加锁顺序不变，仍由调用方先锁团队再锁项目。
     *
     * @return 实际写入行数；调用方在行数为 0 时按失败处理
     */
    public int addToTeamConfirmedExpense(long teamBudgetId, BigDecimal amount) {
        return jdbcTemplate.update("""
                UPDATE team_budget
                SET confirmed_expense = confirmed_expense + :amount
                WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("id", teamBudgetId)
                .addValue("amount", amount));
    }

    /**
     * 调整项目已确认支出：与团队同额、同事务、同操作编号。
     *
     * @return 实际写入行数；调用方在行数为 0 时按失败处理
     */
    public int addToProjectConfirmedExpense(long projectBudgetId, BigDecimal amount) {
        return jdbcTemplate.update("""
                UPDATE project_budget
                SET confirmed_expense = confirmed_expense + :amount
                WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("id", projectBudgetId)
                .addValue("amount", amount));
    }
}
