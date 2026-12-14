package com.computenexus.service;

import com.computenexus.domain.Offer;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.QuoteStatus;
import com.computenexus.domain.RecommendationResult;
import com.computenexus.domain.RecommendationResultStatus;
import com.computenexus.dto.CostEstimateRequest;
import com.computenexus.dto.CostEstimateResponse;
import com.computenexus.mapper.OfferRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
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
 * <p>候选按 4-3 的排序偏好排列，同序位按方案编号稳定排列。
 */
@Service
public class RecommendationScreeningService {

    private final OfferRepository offerRepository;

    private final CostEstimateService costEstimateService;
    private final ObjectMapper objectMapper;

    public RecommendationScreeningService(OfferRepository offerRepository,
                                          CostEstimateService costEstimateService, ObjectMapper objectMapper) {
        this.offerRepository = offerRepository;
        this.costEstimateService = costEstimateService;
        this.objectMapper = objectMapper;
    }

    public List<RecommendationResult> screen(BigDecimal rentalDurationHours, BigDecimal budgetAmount,
                                             String currency, RecommendationConditions conditions,
                                             RecommendationSortPreferences preferences, Instant recordedAt) {
        CostEstimateRequest costRequest = new CostEstimateRequest();
        costRequest.setDurationHours(rentalDurationHours);

        List<Screened> screened = new ArrayList<>();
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
            if (!Boolean.TRUE.equals(
                    BudgetEligibility.withinBudget(cost, budgetAmount, currency))) {
                continue;
            }
            if (!conditions.confirmedSatisfiedBy(offer, cost, currency)) {
                continue;
            }
            screened.add(new Screened(offer, cost, new RecommendationSortPreferences.Candidate(
                    offer.getGpuModelName(), cost.estimatedTotalCost(), cost.currency(), offer.getId())));
        }
        screened.sort((left, right) -> preferences.comparator().compare(left.candidate(), right.candidate()));

        // 排序后按顺序写入结果与每行排序依据；筛选只决定候选资格，顺序只由偏好与稳定顺序决定。
        List<RecommendationResult> results = new ArrayList<>();
        for (Screened match : screened) {
            results.add(matchedResult(match.offer(), match.cost(),
                    preferences.sortBasisFor(match.candidate(), objectMapper), recordedAt));
        }
        return results;
    }

    /** 同一条候选的方案、费用估算与排序键：排序与结果行来自同一份数据。 */
    private record Screened(Offer offer, CostEstimateResponse cost,
                            RecommendationSortPreferences.Candidate candidate) {
    }

    private RecommendationResult matchedResult(Offer offer, CostEstimateResponse cost,
                                               String sortBasis, Instant recordedAt) {
        RecommendationResult result = new RecommendationResult();
        result.setOfferId(offer.getId());
        result.setQuoteId(offer.getLatestQuote().getId());
        result.setEstimatedTotalCost(cost.estimatedTotalCost());
        result.setCurrency(cost.currency());
        result.setStatus(RecommendationResultStatus.MATCHED);
        result.setSortBasis(sortBasis);
        result.setRecordedAt(recordedAt);
        return result;
    }
}
