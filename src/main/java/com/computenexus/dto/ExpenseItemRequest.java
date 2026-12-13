package com.computenexus.dto;

/**
 * 费用明细请求条目：分项名称与金额。
 *
 * <p>金额按字符串接收，由服务层统一解析并给出 {@code INVALID_AMOUNT}，
 * 避免容器把格式错误变成默认错误页（沿用算力申请提交的入参口径）。
 */
public class ExpenseItemRequest {

    /** 分项名称，例如算力费用、存储费用。 */
    private String name;

    /** 分项金额，必须大于 0 且最多两位小数。 */
    private String amount;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getAmount() {
        return amount;
    }

    public void setAmount(String amount) {
        this.amount = amount;
    }
}
