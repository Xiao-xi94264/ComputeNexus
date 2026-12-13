package com.computenexus.service;

import com.computenexus.domain.Offer;
import com.computenexus.domain.ReferenceQuote;
import com.computenexus.dto.CostEstimateResponse;

import java.math.BigDecimal;

/**
 * 已核对有效报价的方案报价提案：一次提交或重提所依据的方案、报价、金额、时长与估算结果。
 *
 * <p>估算结果与随后落库的快照同源：{@link ApplicationProposalAssembler} 从同一份已读报价
 * 生成预计总费用或已知费用与待确认项，避免两次读取之间报价更新导致快照与估算取自不同版本。
 */
public record ApplicationProposal(Offer offer,
                                  ReferenceQuote quote,
                                  BigDecimal requestedAmount,
                                  BigDecimal rentalDurationHours,
                                  CostEstimateResponse estimate) {
}
