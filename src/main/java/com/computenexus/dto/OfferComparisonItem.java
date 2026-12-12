package com.computenexus.dto;

import com.computenexus.domain.OfferEntryStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 对比结果中的单条方案：配置、要求匹配情况、费用结果、官方入口可用性与预算符合标记。
 *
 * <p>不达标的方案仍并排返回：费用按 01、02 票口径给出预计总费用或已知费用与待确认项，
 * 缺有效报价时同样保留配置查看。官方入口地址仅已确认可用时返回。
 * 请求未提出配套要求时省略 {@code requirementMatches}；
 * 请求未提供预算、或方案缺费、待核验、历史报价或币种不同时省略 {@code withinBudget}。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OfferComparisonItem(Long offerId,
                                  String platformName,
                                  String gpuModelName,
                                  int gpuCount,
                                  String configuration,
                                  OfferEntryStatus entryStatus,
                                  String rentalEntryUrl,
                                  List<RequirementMatchView> requirementMatches,
                                  CostEstimateResponse cost,
                                  Boolean withinBudget) {
}
