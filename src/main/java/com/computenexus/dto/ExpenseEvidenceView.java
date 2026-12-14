package com.computenexus.dto;

import com.computenexus.domain.ExpenseEvidence;

import java.time.Instant;

/**
 * 按费用登记编号读取的凭证条目：只含定位凭证所需的编号、链接与记录时间。
 */
public record ExpenseEvidenceView(long evidenceId, String evidenceUrl, Instant recordedAt) {

    /**
     * 从落库凭证装配视图：费用登记的读取入口共用这一份映射，不各写一份字段搬运。
     */
    public static ExpenseEvidenceView of(ExpenseEvidence evidence) {
        return new ExpenseEvidenceView(evidence.getId(), evidence.getEvidenceUrl(), evidence.getRecordedAt());
    }
}
