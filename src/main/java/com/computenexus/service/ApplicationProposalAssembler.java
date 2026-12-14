package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.DomesticCurrency;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationSnapshot;
import com.computenexus.domain.Offer;
import com.computenexus.domain.QuoteStatus;
import com.computenexus.domain.ReferenceQuote;
import com.computenexus.dto.CostEstimateRequest;
import com.computenexus.dto.CostEstimateResponse;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 方案报价提案装配：初次提交（02 票）与退回后重提（04 票）共用同一套入参校验、有效报价核对、
 * 估算与快照组装规则，使两次提交的业务口径不会各写一份而漂移。
 *
 * <p>校验顺序与 02 票一致：先校入参（编号、申请金额、租用时长，非法返回 422
 * {@code INVALID_INPUT}），再按会话与团队权限之后读取方案与报价；报价待核验或已过期返回
 * 409 {@code QUOTE_UPDATE_REQUIRED}，报价币种与团队固定币种不一致返回 409
 * {@code CURRENCY_MISMATCH}（规格 2.1 与规格复核清单的金额币种口径）。
 *
 * <p>估算与快照同源：{@link #resolve} 只读取一次方案与报价，同一份 {@link Offer} 交给
 * {@link CostEstimateService}；{@link #snapshot} 把同一份提案逐列写入快照，配置、计费明细与
 * 核验时间此后不再变化（ADR 0018）。
 */
@Service
public class ApplicationProposalAssembler {

    private static final String OFFER_ID_MESSAGE = "方案编号必须是正整数";

    private static final String AMOUNT_MESSAGE = "申请金额必须是大于 0 且最多两位小数的数值";

    private static final String DURATION_MESSAGE = "租用时长必须是大于 0 的数值";

    private static final String QUOTE_UPDATE_REQUIRED_MESSAGE = "报价待核验或已过期，请更新报价后重新提交";

    private static final String CURRENCY_MISMATCH_MESSAGE = "报价币种与团队预算币种不一致";

    /** 金额允许的小数位数，沿用规格复核清单的金额口径；按数值判断，尾随零不占位数。 */
    private static final int MONEY_SCALE = 2;

    private final OfferQueryService offerQueryService;

    private final CostEstimateService costEstimateService;

    private final ApplicationRequestParser requestParser;

    public ApplicationProposalAssembler(OfferQueryService offerQueryService,
                                        CostEstimateService costEstimateService,
                                        ApplicationRequestParser requestParser) {
        this.offerQueryService = offerQueryService;
        this.costEstimateService = costEstimateService;
        this.requestParser = requestParser;
    }

    /**
     * 校验并解析提案入参：编号、申请金额与租用时长。
     *
     * @param offerIdRaw          方案编号
     * @param requestedAmountRaw  申请金额，最多两位小数且大于 0
     * @param durationHoursRaw    租用时长（小时），大于 0
     * @throws BizException 任一项缺失或非法返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}
     */
    public ApplicationProposalInput parseInputs(String offerIdRaw, String requestedAmountRaw,
                                                String durationHoursRaw) {
        return new ApplicationProposalInput(requestParser.positive(offerIdRaw, OFFER_ID_MESSAGE),
                parseAmount(requestedAmountRaw), parseDuration(durationHoursRaw));
    }

    /**
     * 按已解析入参读取有效报价，并与团队固定币种核对，生成同一份估算结果。
     *
     * @param input            已通过 {@link #parseInputs} 的入参
     * @param expectedCurrency 团队固定币种，申请金额币种的唯一来源
     * @throws BizException 方案不存在返回 {@link ErrorCode#OFFER_NOT_FOUND}；
     *                      报价待核验或已过期返回 {@link ErrorCode#QUOTE_UPDATE_REQUIRED}；
     *                      报价币种与团队币种不一致返回 {@link ErrorCode#CURRENCY_MISMATCH}
     */
    public ApplicationProposal resolve(ApplicationProposalInput input, String expectedCurrency) {
        Offer offer = DomesticCurrency.CNY.equals(expectedCurrency)
                ? offerQueryService.getPublicOffer(Long.toString(input.offerId()))
                : offerQueryService.getStoredOffer(input.offerId());
        ReferenceQuote quote = offer.getLatestQuote();
        QuoteStatus quoteStatus = offerQueryService.quoteStatus(quote);
        if (quote == null || quoteStatus != QuoteStatus.VALID) {
            throw new BizException(ErrorCode.QUOTE_UPDATE_REQUIRED, QUOTE_UPDATE_REQUIRED_MESSAGE);
        }
        if (!expectedCurrency.equals(quote.getCurrency())) {
            throw new BizException(ErrorCode.CURRENCY_MISMATCH, CURRENCY_MISMATCH_MESSAGE);
        }

        // 把本次已读取的方案与报价交给费用估算的同一口径，不做二次读取，
        // 避免两次读取之间报价更新导致快照与估算取自不同版本。
        CostEstimateRequest estimateRequest = new CostEstimateRequest();
        estimateRequest.setDurationHours(input.rentalDurationHours());
        CostEstimateResponse estimate = costEstimateService.estimate(offer, estimateRequest);

        return new ApplicationProposal(offer, quote, input.requestedAmount(), input.rentalDurationHours(),
                estimate);
    }

    /**
     * 按提案组装一版快照：配置文本、计费明细与核验时间按提案取值落库，此后不再变化。
     *
     * @param applicationId 关联的算力申请编号
     * @param proposal      已核对的有效报价与估算结果
     * @param revision      修订序号，首版为 1，重提与方案变更递增
     * @param now           记录时间
     */
    public ApplicationSnapshot snapshot(long applicationId, ApplicationProposal proposal, int revision,
                                        Instant now) {
        ApplicationSnapshot snapshot = new ApplicationSnapshot();
        snapshot.setApplicationId(applicationId);
        snapshot.setOfferId(proposal.offer().getId());
        snapshot.setPlatformName(proposal.offer().getPlatformName());
        snapshot.setGpuModelName(proposal.offer().getGpuModelName());
        snapshot.setGpuCount(proposal.offer().getGpuCount());
        snapshot.setConfiguration(proposal.offer().getConfiguration());
        snapshot.setRentalDurationHours(proposal.rentalDurationHours());
        snapshot.setCurrency(proposal.quote().getCurrency());
        snapshot.setBillingMode(proposal.quote().getBillingMode());
        snapshot.setUnitPrice(proposal.quote().getUnitPrice());
        snapshot.setFixedFee(proposal.quote().getFixedFee());
        snapshot.setBillingQuantity(proposal.quote().getBillingQuantity());
        snapshot.setMandatoryFee(proposal.quote().getMandatoryFee());
        snapshot.setSourceUrl(proposal.quote().getSourceUrl());
        snapshot.setVerifiedAt(proposal.quote().getVerifiedAt());
        snapshot.setRequestedAmount(proposal.requestedAmount());
        snapshot.setRevision(revision);
        snapshot.setEstimatedTotalCost(proposal.estimate().estimatedTotalCost());
        snapshot.setKnownCost(proposal.estimate().knownCost());
        snapshot.setPendingItems(ApplicationSnapshot.pendingItemsText(proposal.estimate().pendingItems()));
        snapshot.setRecordedAt(now);
        return snapshot;
    }

    private BigDecimal parseAmount(String raw) {
        BigDecimal amount = parseDecimal(raw, AMOUNT_MESSAGE);
        if (amount.signum() <= 0 || amount.stripTrailingZeros().scale() > MONEY_SCALE) {
            throw invalidInput(AMOUNT_MESSAGE);
        }
        return amount;
    }

    private BigDecimal parseDuration(String raw) {
        BigDecimal duration = parseDecimal(raw, DURATION_MESSAGE);
        if (duration.signum() <= 0) {
            throw invalidInput(DURATION_MESSAGE);
        }
        return duration;
    }

    private BigDecimal parseDecimal(String raw, String message) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(message);
        }
        try {
            return new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(message);
        }
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.APPLICATION_INVALID_INPUT, message);
    }
}
