package com.computenexus.dto;

import com.computenexus.domain.OfferEntryStatus;

/**
 * 管理员核对官方租赁入口后的响应：方案编号、更新后的入口状态与库内入口地址。
 *
 * <p>规格第 4 节要求返回「更新后的入口状态」。入口地址一并返回，便于管理员在同一次响应中确认
 * 本次核对落在哪条地址上，尤其是地址变更后回落到尚未确认可用的情况。
 */
public record OfferEntryStatusResponse(long offerId,
                                       OfferEntryStatus entryStatus,
                                       String rentalEntryUrl) {
}
