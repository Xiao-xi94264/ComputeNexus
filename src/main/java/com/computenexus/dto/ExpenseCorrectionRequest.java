package com.computenexus.dto;

public record ExpenseCorrectionRequest(String operationNumber, String correctedAmount, String reason) {
}
