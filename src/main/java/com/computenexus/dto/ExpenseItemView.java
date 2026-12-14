package com.computenexus.dto;

import com.computenexus.domain.ExpenseItem;

import java.math.BigDecimal;

/**
 * 费用明细条目：只含定位明细所需的编号、名称与金额，随费用登记一并返回。
 */
public record ExpenseItemView(long itemId, String name, BigDecimal amount) {

    /**
     * 从落库明细装配视图：费用登记的读取入口共用这一份映射，不各写一份字段搬运。
     */
    public static ExpenseItemView of(ExpenseItem item) {
        return new ExpenseItemView(item.getId(), item.getName(), item.getAmount());
    }
}
