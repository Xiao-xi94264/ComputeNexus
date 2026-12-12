package com.computenexus.domain;

import org.springframework.data.annotation.Id;

import java.time.Instant;

/**
 * 费用凭证（Spring Data JDBC 实体）：用来核对实际费用的账单、截图等材料。
 *
 * <p>凭证链接指向受控地址，与所属费用登记在读取时一并返回；同一份登记下同一链接只保存一次。
 */
public class ExpenseEvidence {

    @Id
    private Long id;

    /** 所属费用登记。 */
    private Long expenseId;

    /** 凭证链接。 */
    private String evidenceUrl;

    /** 记录时间。 */
    private Instant recordedAt;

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

    public String getEvidenceUrl() {
        return evidenceUrl;
    }

    public void setEvidenceUrl(String evidenceUrl) {
        this.evidenceUrl = evidenceUrl;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(Instant recordedAt) {
        this.recordedAt = recordedAt;
    }
}
