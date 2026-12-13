package com.computenexus.domain;

import org.springframework.data.annotation.Id;

import java.math.BigDecimal;

/**
 * 费用明细（Spring Data JDBC 实体）：一份费用登记下的算力、存储、流量等分项费用。
 *
 * <p>实际费用等于同一登记下全部明细的合计；明细本身不保存币种，币种随所属费用登记
 * 沿用算力申请的币种，避免同一份登记出现两种币种。
 */
public class ExpenseItem {

    @Id
    private Long id;

    /** 所属费用登记。 */
    private Long expenseId;

    /** 分项名称，例如算力费用、存储费用、流量费用。 */
    private String name;

    /** 分项金额，保留两位小数且必须大于 0。 */
    private BigDecimal amount;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getExpenseId() {
        return expenseId;
    }

    public void setExpenseId(Long expenseId) {
        this.expenseId = expenseId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }
}
