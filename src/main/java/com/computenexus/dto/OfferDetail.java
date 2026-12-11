package com.computenexus.dto;

import com.computenexus.domain.OfferEntryStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 公开方案详情：配置、方案来源链接、最新可展示报价、入口状态。
 *
 * <p>{@code rentalEntryUrl} 仅在入口状态为已确认可用时返回；尚未确认可用或已确认失效时省略，
 * 调用方只能看到入口状态。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OfferDetail(long offerId,
                          String platformName,
                          String gpuModel,
                          int gpuCount,
                          String configuration,
                          String sourceUrl,
                          OfferEntryStatus entryStatus,
                          String rentalEntryUrl,
                          OfferQuoteView latestQuote) {
}
