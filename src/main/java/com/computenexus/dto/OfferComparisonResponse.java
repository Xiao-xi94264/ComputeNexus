package com.computenexus.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 方案对比结果：去重后的各方案配置、要求匹配情况、费用结果、可用入口、默认价格排名与预算符合标记。
 *
 * <p>方案保持请求中编号首次出现的顺序；同一编号只出现一次。
 * {@code priceRankings} 是按同 GPU 型号、同卡数、同币种划分的可比范围组，
 * 只包含报价有效且预计总费用完整的方案；缺费、待核验与历史报价保留在
 * {@code offers} 列表中展示，但不获得默认价格名次。预算符合标记在符合比较条件的 {@code offers} 条目中返回。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OfferComparisonResponse(List<OfferComparisonItem> offers,
                                      List<PriceRankingGroup> priceRankings) {
}
