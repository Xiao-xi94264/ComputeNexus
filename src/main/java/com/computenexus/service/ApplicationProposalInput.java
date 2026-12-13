package com.computenexus.service;

import java.math.BigDecimal;

/**
 * 已通过入参校验的方案报价提案：初次提交与退回后重提使用的同一份入参取值。
 *
 * <p>只承载解析结果，不做业务判定；编号、金额与租用时长的校验口径集中在
 * {@link ApplicationProposalAssembler}，避免两个入口各写一份规则。
 */
public record ApplicationProposalInput(long offerId, BigDecimal requestedAmount, BigDecimal rentalDurationHours) {
}
