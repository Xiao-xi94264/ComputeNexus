package com.computenexus.dto;

import com.computenexus.domain.TeamBudget;

import java.math.BigDecimal;

/**
 * 团队负责人可见的完整团队预算。
 */
public record TeamBudgetOwnerView(String currency, BigDecimal totalBudget, BigDecimal confirmedExpense,
                                  BigDecimal occupiedBudget, BigDecimal availableBudget)
        implements TeamBudgetView {

    /**
     * 读取与配置两个入口共用同一份字段映射，避免字段顺序在两处漂移。
     */
    public static TeamBudgetOwnerView of(TeamBudget budget) {
        return new TeamBudgetOwnerView(budget.getCurrency(), budget.getTotalBudget(),
                budget.getConfirmedExpense(), budget.getOccupiedBudget(), budget.availableBudget());
    }
}
