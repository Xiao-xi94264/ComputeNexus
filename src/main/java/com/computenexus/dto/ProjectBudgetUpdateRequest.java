package com.computenexus.dto;

import java.math.BigDecimal;

/**
 * 项目上限配置入参。{@code projectLimit} 为本次要生效的项目上限。
 *
 * <p>项目预算不接收币种：所属项目与团队共用团队已固定的币种。
 */
public record ProjectBudgetUpdateRequest(BigDecimal projectLimit) {
}
