package com.computenexus.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record RecommendationConstraintChangeView(int previousRevision,
                                                  JsonNode previousConditions,
                                                  BigDecimal previousRentalDurationHours,
                                                  BigDecimal previousBudgetAmount,
                                                  String previousCurrency,
                                                  JsonNode confirmedChanges,
                                                  Instant recordedAt,
                                                  List<RecommendationClarificationView> previousClarifications,
                                                  List<RecommendationResultView> previousAlternatives,
                                                  JsonNode previousNoMatchReasons) {
}
