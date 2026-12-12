package com.computenexus.dto;

import com.computenexus.domain.ApplicationSnapshot;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 方案和报价快照视图：提交时的方案配置、租用时长、来源、核验时间、计费明细与申请金额。
 *
 * <p>预计总费用在估算完整时有值；费用不全时返回已知费用与待确认项，不出预计总费用。
 * 响应随算力申请返回，也由申请详情读取，字段值始终来自快照落库内容，
 * 不随后续方案配置与报价更新而变化（ADR 0018）。
 * 提交响应与详情读取共用同一装配，保证两处响应同源。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApplicationSnapshotView(long offerId,
                                      String platformName,
                                      String gpuModelName,
                                      int gpuCount,
                                      String configuration,
                                      BigDecimal rentalDurationHours,
                                      String currency,
                                      String billingMode,
                                      BigDecimal unitPrice,
                                      BigDecimal fixedFee,
                                      BigDecimal billingQuantity,
                                      BigDecimal mandatoryFee,
                                      String sourceUrl,
                                      Instant verifiedAt,
                                      BigDecimal requestedAmount,
                                      int revision,
                                      BigDecimal estimatedTotalCost,
                                      BigDecimal knownCost,
                                      List<String> pendingItems) {

    /**
     * 从落库快照装配视图：唯一的装配入口，提交与详情读取都经过这里。
     */
    public static ApplicationSnapshotView from(ApplicationSnapshot snapshot) {
        return new ApplicationSnapshotView(snapshot.getOfferId(), snapshot.getPlatformName(),
                snapshot.getGpuModelName(), snapshot.getGpuCount(), snapshot.getConfiguration(),
                snapshot.getRentalDurationHours(), snapshot.getCurrency(), snapshot.getBillingMode(),
                snapshot.getUnitPrice(), snapshot.getFixedFee(), snapshot.getBillingQuantity(),
                snapshot.getMandatoryFee(), snapshot.getSourceUrl(), snapshot.getVerifiedAt(),
                snapshot.getRequestedAmount(), snapshot.getRevision(), snapshot.getEstimatedTotalCost(),
                snapshot.getKnownCost(), snapshot.pendingItemList());
    }
}
