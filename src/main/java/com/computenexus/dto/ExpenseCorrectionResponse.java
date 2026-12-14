package com.computenexus.dto;

import com.computenexus.domain.ExpenseCorrection;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.math.BigDecimal;

public record ExpenseCorrectionResponse(BigDecimal originalConfirmedAmount,
                                        @JsonUnwrapped ExpenseCorrection correction) {
}
