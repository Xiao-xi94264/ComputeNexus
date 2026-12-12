package com.computenexus.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 方案对比结果：去重后的各方案配置、要求匹配情况、费用结果、可用入口与预算符合标记。
 *
 * <p>方案保持请求中编号首次出现的顺序；同一编号只出现一次。
 * 价格排名由 04 票在同一响应上扩展。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OfferComparisonResponse(List<OfferComparisonItem> offers) {
}
