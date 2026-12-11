package com.computenexus.dto;

import java.math.BigDecimal;

/**
 * 团队负责人可见的完整团队预算。
 */
public record TeamBudgetOwnerView(String currency, BigDecimal totalBudget, BigDecimal confirmedExpense,
                                  BigDecimal occupiedBudget, BigDecimal availableBudget)
        implements TeamBudgetView {
}
