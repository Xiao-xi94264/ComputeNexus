package com.computenexus.service;

import com.computenexus.domain.Offer;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.QuoteStatus;
import com.computenexus.domain.RecommendationResult;
import com.computenexus.domain.RecommendationResultStatus;
import com.computenexus.dto.CostEstimateRequest;
import com.computenexus.dto.CostEstimateResponse;
import com.computenexus.mapper.OfferRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 按必须条件与预算筛选推荐候选：创建需求与接受追问回答后共用同一口径。
 *
 * <p>筛选口径（ADR 0012、0010 与比价规格 05 票）：
 * 一条方案只有同时具备下列全部条件才进入预算内推荐——
 *
 * <ol>
 *   <li>有效报价：报价已成功核验且未到到期时间，历史报价与待核验报价不参与；</li>
 *   <li>完整预计总费用：时长、用量与计费明细齐全，缺费方案不参与；</li>
 *   <li>官方租赁入口已确认可用：尚未确认可用与已确认失效的方案不参与；</li>
 *   <li>同币种且预计总费用不超过本次预算（复用 {@link BudgetEligibility} 与 05 票口径）；</li>
 *   <li>已确认满足用户全部必须条件（{@link RecommendationConditions}）。</li>
 * </ol>
 *
 * <p>无法核实的必须条件（显存、CPU、内存、存储）不能作为达标证据（3-3 已确认口径），
 * 因此含这类条件时保留原条件但给出无匹配方案，不自动放宽、也不把未知当达标。
 *
 * <p>结果按方案编号升序稳定排列；排序偏好由 03 票在同一结果上实现。
 */
@Service
public class RecommendationScreeningService {

    private final OfferRepository offerRepository;

    private final CostEstimateService costEstimateService;

    public RecommendationScreeningService(OfferRepository offerRepository,
                                          CostEstimateService costEstimateService) {
        this.offerRepository = offerRepository;
        this.costEstimateService = costEstimateService;
    }

    /**
     * 按方案编号升序扫描全部方案，保留同时满足价格、费用、入口与必须条件的候选。
     *
     * <p>费用估算复用 01、02 票的 {@link CostEstimateService}（按卡默认取方案卡数）；
     * 报价状态由该服务按 {@link OfferQueryService#quoteStatus} 的同一时钟判定。
     *
     * @param rentalDurationHours 租用时长，调用方保证已明确且大于 0
     * @param budgetAmount        预算金额，调用方保证已明确且大于 0
     * @param currency            预算币种
     * @param conditions          用户已明确的必须条件
     * @param recordedAt          本次筛选的记录时间
     */
    public List<RecommendationResult> screen(BigDecimal rentalDurationHours, BigDecimal budgetAmount,
                                             String currency, RecommendationConditions conditions,
                                             Instant recordedAt) {
        CostEstimateRequest costRequest = new CostEstimateRequest();
        costRequest.setDurationHours(rentalDurationHours);

        List<RecommendationResult> results = new ArrayList<>();
        for (Offer offer : offerRepository.findAllWithLatestQuote()) {
            CostEstimateResponse cost = costEstimateService.estimate(offer, costRequest);
            // 显式校验报价状态：历史报价与待核验报价不作为当前决策依据（ADR 0010）。
            if (cost.quoteStatus() != QuoteStatus.VALID || cost.estimatedTotalCost() == null) {
                continue;
            }
            // 官方入口必须已确认可用：尚未确认可用与已确认失效都不进入推荐。
            if (offer.getEntryStatus() != OfferEntryStatus.CONFIRMED_AVAILABLE) {
                continue;
            }
            // 同币种且不超过预算；无法判断（异币种）与超过预算都不进入预算内推荐。
            if (!Boolean.TRUE.equals(BudgetEligibility.withinBudget(cost, budgetAmount, currency))) {
                continue;
            }
            if (!conditions.confirmedSatisfiedBy(offer, cost, currency)) {
                continue;
            }
            results.add(matchedResult(offer, cost, recordedAt));
        }
        return results;
    }

    private RecommendationResult matchedResult(Offer offer, CostEstimateResponse cost, Instant recordedAt) {
        RecommendationResult result = new RecommendationResult();
        result.setOfferId(offer.getId());
        result.setQuoteId(offer.getLatestQuote().getId());
        result.setEstimatedTotalCost(cost.estimatedTotalCost());
        result.setCurrency(cost.currency());
        result.setStatus(RecommendationResultStatus.MATCHED);
        result.setRecordedAt(recordedAt);
        return result;
    }
}
