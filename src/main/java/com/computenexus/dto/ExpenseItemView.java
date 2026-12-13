package com.computenexus.dto;

import java.math.BigDecimal;

/**
 * 费用明细条目：只含定位明细所需的编号、名称与金额，随费用登记一并返回。
 */
public record ExpenseItemView(long itemId, String name, BigDecimal amount) {
}
