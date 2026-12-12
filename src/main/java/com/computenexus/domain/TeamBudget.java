package com.computenexus.domain;

import org.springframework.data.annotation.Id;

import java.math.BigDecimal;

/**
 * 团队预算（Spring Data JDBC 实体）。
 * 一个团队至多一条预算记录，币种在首次配置后固定；可用预算按
 * 团队总预算减去已确认支出与已占用预算计算，不落冗余列。
 */
public class TeamBudget {

    @Id
    private Long id;

    private Long teamId;

    private String currency;

    private BigDecimal totalBudget;

    private BigDecimal confirmedExpense;

    private BigDecimal occupiedBudget;

    public TeamBudget() {
    }

    /**
     * 首次配置：币种在此时固定，已确认支出与已占用预算从零开始。
     * 小数位由 {@code team_budget} 的 {@code DECIMAL(14, 2)} 列决定，实体不重复声明精度。
     */
    public TeamBudget(Long teamId, String currency, BigDecimal totalBudget) {
        this.teamId = teamId;
        this.currency = currency;
        this.totalBudget = totalBudget;
        this.confirmedExpense = BigDecimal.ZERO;
        this.occupiedBudget = BigDecimal.ZERO;
    }

    /**
     * 已确认支出与已占用预算之和：降低额度时的下限。
     */
    public BigDecimal usedBudget() {
        return confirmedExpense.add(occupiedBudget);
    }

    /**
     * 可用预算：团队总预算减去已确认支出与已占用预算。
     */
    public BigDecimal availableBudget() {
        return totalBudget.subtract(confirmedExpense).subtract(occupiedBudget);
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

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public BigDecimal getTotalBudget() {
        return totalBudget;
    }

    public void setTotalBudget(BigDecimal totalBudget) {
        this.totalBudget = totalBudget;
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
