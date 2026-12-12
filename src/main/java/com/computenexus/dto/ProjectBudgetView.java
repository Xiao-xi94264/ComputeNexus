package com.computenexus.dto;

import com.computenexus.domain.ProjectBudget;

import java.math.BigDecimal;

/**
 * 项目预算视图。项目预算只对所属团队负责人开放，读取与配置共用同一份字段映射，
 * 避免字段顺序在两处漂移。
 */
public record ProjectBudgetView(BigDecimal projectLimit, BigDecimal confirmedExpense,
                                BigDecimal occupiedBudget, BigDecimal remainingLimit) {

    public static ProjectBudgetView of(ProjectBudget budget) {
        return new ProjectBudgetView(budget.getProjectLimit(), budget.getConfirmedExpense(),
                budget.getOccupiedBudget(), budget.remainingLimit());
    }
}
