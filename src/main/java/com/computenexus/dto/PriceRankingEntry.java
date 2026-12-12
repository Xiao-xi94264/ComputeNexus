package com.computenexus.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;

/**
 * 价格排名中的单条方案：方案编号与预计总费用。
 *
 * <p>只包含报价有效且预计总费用可完整计算的方案（ADR 0008、0010）。
 * 同一组内按预计总费用升序排列，同价按方案编号升序稳定排序。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PriceRankingEntry(Long offerId,
                                BigDecimal estimatedTotalCost) {
}
