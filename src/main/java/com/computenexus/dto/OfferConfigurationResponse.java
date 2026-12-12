package com.computenexus.dto;

import com.computenexus.domain.GpuModel;
import com.computenexus.domain.OfferConfiguration;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.Platform;

/**
 * 管理员维护算力租赁方案的成功响应：方案编号、引用的平台与型号、配置、来源与入口状态。
 *
 * <p>平台与型号名称按引用记录带入，便于管理员在同一次响应中核对本次写入的关联记录。
 * 入口地址原样返回供管理员核对；公开查询是否展示该地址由入口状态决定。
 */
public record OfferConfigurationResponse(long offerId,
                                         long platformId,
                                         String platformName,
                                         long gpuModelId,
                                         String gpuModel,
                                         int gpuCount,
                                         String configuration,
                                         String sourceUrl,
                                         String rentalEntryUrl,
                                         OfferEntryStatus entryStatus) {

    /**
     * 由已写入的方案与它引用的平台、型号组装响应。
     */
    public static OfferConfigurationResponse of(OfferConfiguration offer, Platform platform, GpuModel gpuModel) {
        return new OfferConfigurationResponse(offer.getId(), platform.getId(), platform.getName(),
                gpuModel.getId(), gpuModel.getName(), offer.getGpuCount(), offer.getConfiguration(),
                offer.getSourceUrl(), offer.getRentalEntryUrl(), offer.getEntryStatus());
    }
}
