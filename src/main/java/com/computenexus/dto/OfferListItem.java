package com.computenexus.dto;

import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.QuoteStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * 公开方案列表项：只包含公开可展示的方案、配置、来源链接、入口状态与报价状态。
 *
 * <p>{@code gpuModel} 是 GPU 型号名称，不是编号；对外不暴露平台与型号的内部编号。
 *
 * <p>列表不展示价格，也不给报价到期时间：价格与到期时间只在方案详情中按报价状态展示。
 * 待核验报价没有核验时间，对应字段直接省略。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OfferListItem(long offerId,
                            String platformName,
                            String gpuModel,
                            int gpuCount,
                            String configuration,
                            String sourceUrl,
                            OfferEntryStatus entryStatus,
                            QuoteStatus quoteStatus,
                            Instant quoteVerifiedAt) {
}
