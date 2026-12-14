package com.computenexus.domain;

import org.springframework.data.annotation.Id;

import java.math.BigDecimal;

/**
 * 项目预算（Spring Data JDBC 实体）。
 * 一个团队的一个项目至多一条记录；项目上限合计可以超过团队总预算，
 * 项目剩余额度按项目上限减去已确认支出与已占用预算计算，不落冗余列。
 * 新配置项目预算保存人民币，既有项目预算可沿用团队已固定的币种。
 */
public class ProjectBudget {

    @Id
    private Long id;

    private Long teamId;

    private Long projectId;

    private String currency;

    private BigDecimal projectLimit;

    private BigDecimal confirmedExpense;

    private BigDecimal occupiedBudget;

    public ProjectBudget() {
    }

    /**
     * 首次配置：已确认支出与已占用预算从零开始。
     * 小数位由 {@code project_budget} 的 {@code DECIMAL(14, 2)} 列决定，实体不重复声明精度。
     */
    public ProjectBudget(Long teamId, Long projectId, BigDecimal projectLimit) {
        this.teamId = teamId;
        this.projectId = projectId;
        this.projectLimit = projectLimit;
        this.confirmedExpense = BigDecimal.ZERO;
        this.occupiedBudget = BigDecimal.ZERO;
    }

    /**
     * 已确认支出与已占用预算之和：降低项目上限时的下限。
     */
    public BigDecimal usedBudget() {
        return confirmedExpense.add(occupiedBudget);
    }

    /**
     * 项目剩余额度：项目上限减去已确认支出与已占用预算。
     */
    public BigDecimal remainingLimit() {
        return projectLimit.subtract(confirmedExpense).subtract(occupiedBudget);
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getTeamId() {
        return teamId;
    }

    public void setTeamId(Long teamId) {
        this.teamId = teamId;
    }

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public BigDecimal getProjectLimit() {
        return projectLimit;
    }

    public void setProjectLimit(BigDecimal projectLimit) {
        this.projectLimit = projectLimit;
    }

    public BigDecimal getConfirmedExpense() {
        return confirmedExpense;
    }

    public void setConfirmedExpense(BigDecimal confirmedExpense) {
        this.confirmedExpense = confirmedExpense;
    }

    public BigDecimal getOccupiedBudget() {
        return occupiedBudget;
    }

    public void setOccupiedBudget(BigDecimal occupiedBudget) {
        this.occupiedBudget = occupiedBudget;
    }
}
