package com.computenexus.dto;

import java.math.BigDecimal;

/**
 * 普通成员可见的团队预算：仅可用预算与币种。
 */
public record TeamBudgetMemberView(String currency, BigDecimal availableBudget) implements TeamBudgetView {
}
