package com.computenexus.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 价格排名的一个可比范围组：同 GPU 型号、同卡数、同币种的完整有效报价（ADR 0006）。
 *
 * <p>组内 {@code entries} 按预计总费用升序排列，同价按方案编号升序稳定排序
 * （规格第 5 节）。不同组各自使用自己的币种与排列顺序，组间顺序按方案在
 * 对比列表中的首次出现顺序保持稳定。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PriceRankingGroup(String gpuModelName,
                                int gpuCount,
                                String currency,
                                List<PriceRankingEntry> entries) {
}
