package com.computenexus.service;

import java.math.BigDecimal;

/**
 * 已校验的一项费用明细：名称与金额。
 *
 * <p>属于登记入口的中间值，尚未挂到某份费用登记上；写入时再与登记编号一起组成
 * {@link com.computenexus.domain.ExpenseItem}，避免出现缺父键的半成品实体。
 */
public record ExpenseItemInput(String name, BigDecimal amount) {
}
