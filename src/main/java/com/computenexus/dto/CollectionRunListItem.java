package com.computenexus.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * 采集记录列表项：字段对应规格第 3 节的采集记录。
 *
 * <p>{@code platformName} 是第三方平台名称，{@code offerId} 是该次采集涉及的算力租赁方案编号；
 * {@code recordedAt} 为记录时间。{@code reason} 只在有说明时返回，成功采集不返回该字段。
 *
 * <p>采集记录表与写入由 11、12 票负责，状态与原因的取值也在那时确定；本票只固定查询结果的字段，
 * 采集记录落地前 {@code items} 为空。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CollectionRunListItem(long collectionRunId,
                                    String platformName,
                                    Instant recordedAt,
                                    String status,
                                    String reason,
                                    Long offerId) {
}
