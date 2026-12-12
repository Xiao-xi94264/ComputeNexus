package com.computenexus.dto;

import java.math.BigDecimal;

/**
 * 团队预算配置入参。
 *
 * <p>{@code currency} 只在首次配置时必填；已配置团队再提交时留空即沿用原币种，
 * 填入不同币种按 409 CURRENCY_MISMATCH 拒绝。{@code totalBudget} 为本次要生效的团队总预算。
 */
public record TeamBudgetUpdateRequest(BigDecimal totalBudget, String currency) {
}
