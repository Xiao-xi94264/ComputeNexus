package com.computenexus.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record ExpenseCorrection(long correctionId, long expenseId, String operationNumber,
                                long confirmedByAccountId, BigDecimal amountBefore, BigDecimal amountAfter,
                                BigDecimal difference, String reason, Instant recordedAt) {
}
