package com.computenexus.dto;

import java.time.Instant;

/**
 * 按费用登记编号读取的凭证条目：只含定位凭证所需的编号、链接与记录时间。
 */
public record ExpenseEvidenceView(long evidenceId, String evidenceUrl, Instant recordedAt) {
}
