package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Offer;
import com.computenexus.domain.QuoteStatus;
import com.computenexus.domain.ReferenceQuote;
import com.computenexus.dto.CostEstimateRequest;
import com.computenexus.dto.CostEstimateResponse;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 单方案费用估算：把报价与计划用时、用量计算成预计总费用。
 *
 * <p>公开接口，不判断调用者身份。方案读取与报价状态判定复用 {@link OfferQueryService}
 * 的公开读路径，保证与方案查询相同的编号校验与有效性口径。依据比价规格第 4、5 节与
 * ADR 0007、0008：基础费用 = 计费单价 × 用量 × 时长，按卡计费用租用卡数，
 * 按整机计费用租用整机数；在此之上计入明确的固定费用和可估算的附加费用（必收项）。
 * 已确认的金额口径：固定费用与必收项均按整笔金额各计入一次（为 0.00 视为明确无该项费用）；
 * 报价中的计费用量字段仅登记参考，估算不使用；
 * 请求未带用量时，按卡默认取方案卡数，按整机默认整机数为 1 台。
 *
 * <p>中间计算全程保留精度，只在最终合计时四舍五入到两位小数（{@code HALF_UP}）。
 * 历史报价与待核验报价不作为有效报价，不参与完整估算，也不输出按其金额计算的已知费用：
 * 过期或未核验的价格不能作为当前决策依据。缺时长或必收项时返回已知费用与待确认项，
 * 详细的缺项展示规则由后续票补全。未知计费方式的报价按可展示但无法完整估算处理，
 * 进入待确认项，不抛错。
 */
@Service
public class CostEstimateService {

    /** 按卡计费：计费单价乘租用卡数和租用时长（规格第 5 节）。 */
    static final String BILLING_MODE_PER_GPU = "PER_GPU_HOUR";

    /** 按整机计费：计费单价乘租用整机数和租用时长，整机数与方案的设备配置对应（规格第 5 节）。 */
    static final String BILLING_MODE_PER_MACHINE = "PER_MACHINE_HOUR";

    private static final String DURATION_MESSAGE = "租用时长必须大于 0";

    private static final String QUANTITY_MESSAGE = "计费用量必须大于 0";

    /** 金额最终合计保留的小数位数。 */
    private static final int MONEY_SCALE = 2;

    private final OfferQueryService offerQueryService;

    public CostEstimateService(OfferQueryService offerQueryService) {
        this.offerQueryService = offerQueryService;
    }

    /**
     * 估算指定方案的预计总费用。
     *
     * @param offerId 方案编号，必须为正整数
     * @param request 可选的租用时长与计费用量
     * @throws BizException 编号非法返回 {@link ErrorCode#INVALID_INPUT}，方案不存在返回
     *                      {@link ErrorCode#OFFER_NOT_FOUND}
     */
    public CostEstimateResponse estimate(String offerId, CostEstimateRequest request) {
        validatePositive(request == null ? null : request.getDurationHours(), DURATION_MESSAGE);
        validatePositive(request == null ? null : request.getQuantity(), QUANTITY_MESSAGE);
        return estimate(offerQueryService.getPublicOffer(offerId), request);
    }

    /**
     * 对调用者已读取的方案做估算，供需要在同一份方案与报价数据上同时生成
     * 估算结果与其他产物的入口复用（如申请提交的快照），避免二次读取之间
     * 报价被更新导致估算与快照取自不同版本。
     *
     * <p>入参校验由调用方负责：本方法不做时长与用量的正数校验。
     *
     * @param offer   已按公开读路径读取的方案，含最新报价
     * @param request 可选的租用时长与计费用量
     */
    public CostEstimateResponse estimate(Offer offer, CostEstimateRequest request) {
        ReferenceQuote quote = offer.getLatestQuote();
        QuoteStatus status = offerQueryService.quoteStatus(quote);

        // 历史报价与待核验报价不作为有效报价参与完整估算：只返回报价状态与可展示信息。
        if (quote == null || status != QuoteStatus.VALID) {
            return new CostEstimateResponse(offer.getId(), status,
                    quote == null ? null : quote.getCurrency(),
                    quote == null ? null : quote.getVerifiedAt(),
                    null, null, List.of("有效报价"));
        }

        List<String> pendingItems = new ArrayList<>();
        BigDecimal durationHours = request == null ? null : request.getDurationHours();
        BigDecimal quantityInput = request == null ? null : request.getQuantity();
        if (durationHours == null) {
            pendingItems.add("租用时长");
        }
        if (quote.getMandatoryFee() == null) {
            pendingItems.add("必收项");
        }

        // 计费方式决定用量的解释口径；无法识别的计费方式进入待确认项。
        Integer defaultQuantity = null;
        switch (quote.getBillingMode() == null ? "" : quote.getBillingMode().trim()) {
            case BILLING_MODE_PER_GPU -> defaultQuantity = offer.getGpuCount();
            case BILLING_MODE_PER_MACHINE -> defaultQuantity = 1;
            default -> pendingItems.add("计费方式");
        }

        BigDecimal baseCost = null;
        if (durationHours != null && defaultQuantity != null) {
            BigDecimal quantity = quantityInput == null ? BigDecimal.valueOf(defaultQuantity) : quantityInput;
            baseCost = quote.getUnitPrice().multiply(quantity).multiply(durationHours);
        }

        if (pendingItems.isEmpty()) {
            BigDecimal total = baseCost
                    .add(orZero(quote.getFixedFee()))
                    .add(orZero(quote.getMandatoryFee()));
            return new CostEstimateResponse(offer.getId(), status, quote.getCurrency(),
                    quote.getVerifiedAt(), total.setScale(MONEY_SCALE, RoundingMode.HALF_UP),
                    null, null);
        }

        // 无法完整估算：已知费用只含现有价格与用量信息能够计算的部分。
        BigDecimal knownCost = null;
        if (baseCost != null) {
            knownCost = baseCost;
        }
        if (quote.getFixedFee() != null) {
            knownCost = knownCost == null ? quote.getFixedFee() : knownCost.add(quote.getFixedFee());
        }
        if (quote.getMandatoryFee() != null) {
            knownCost = knownCost == null ? quote.getMandatoryFee() : knownCost.add(quote.getMandatoryFee());
        }
        return new CostEstimateResponse(offer.getId(), status, quote.getCurrency(),
                quote.getVerifiedAt(), null,
                knownCost == null ? null : knownCost.setScale(MONEY_SCALE, RoundingMode.HALF_UP),
                List.copyOf(pendingItems));
    }

    private void validatePositive(BigDecimal value, String message) {
        if (value != null && value.signum() <= 0) {
            throw new BizException(ErrorCode.INVALID_INPUT, message);
        }
    }

    private BigDecimal orZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
