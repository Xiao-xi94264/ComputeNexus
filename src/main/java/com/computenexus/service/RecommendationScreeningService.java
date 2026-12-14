package com.computenexus.service;

import com.computenexus.domain.Offer;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.QuoteStatus;
import com.computenexus.domain.RecommendationRequestStatus;
import com.computenexus.domain.RecommendationResult;
import com.computenexus.domain.RecommendationResultStatus;
import com.computenexus.dto.CostEstimateRequest;
import com.computenexus.dto.CostEstimateResponse;
import com.computenexus.mapper.OfferRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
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

    public Screening screen(BigDecimal rentalDurationHours, BigDecimal budgetAmount,
                            String currency, RecommendationConditions conditions,
                            RecommendationSortPreferences preferences, Instant recordedAt) {
        CostEstimateRequest costRequest = new CostEstimateRequest();
        costRequest.setDurationHours(rentalDurationHours);

        List<Screened> screened = new ArrayList<>();
        List<RecommendationResult> alternatives = new ArrayList<>();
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
            ArrayNode gaps = objectMapper.createArrayNode();
            Boolean withinBudget = BudgetEligibility.withinBudget(cost, budgetAmount, currency);
            if (withinBudget == null) {
                gaps.addObject().put("field", "currency").put("reason", "CURRENCY_MISMATCH")
                        .put("expected", currency).put("actual", cost.currency());
            } else if (!withinBudget) {
                RecommendationConditions.addAmountGap(gaps, "budgetAmount", budgetAmount, cost.estimatedTotalCost());
            }
            conditions.explainGaps(offer, cost, currency, gaps);
            if (!gaps.isEmpty()) {
                RecommendationResult alternative = resultFor(offer, cost, RecommendationResultStatus.ALTERNATIVE,
                        recordedAt);
                alternative.setUnmetConditions(gaps.toString());
                alternatives.add(alternative);
                continue;
            }
            screened.add(new Screened(offer, cost, new RecommendationSortPreferences.Candidate(
                    offer.getGpuModelName(), cost.estimatedTotalCost(), cost.currency(), offer.getId())));
        }
        if (screened.isEmpty()) {
            return new Screening(RecommendationRequestStatus.NO_MATCH, alternatives);
        }
        screened.sort((left, right) -> preferences.comparator().compare(left.candidate(), right.candidate()));

        // 排序后按顺序写入结果与每行排序依据；筛选只决定候选资格，顺序只由偏好与稳定顺序决定。
        List<RecommendationResult> results = new ArrayList<>();
        for (Screened match : screened) {
            RecommendationResult result = resultFor(match.offer(), match.cost(), RecommendationResultStatus.MATCHED,
                    recordedAt);
            result.setSortBasis(preferences.sortBasisFor(match.candidate(), objectMapper));
            results.add(result);
        }
        return new Screening(RecommendationRequestStatus.MATCHED, results);
    }

    /** 同一条候选的方案、费用估算与排序键：排序与结果行来自同一份数据。 */
    private record Screened(Offer offer, CostEstimateResponse cost,
                            RecommendationSortPreferences.Candidate candidate) {
    }

    public record Screening(RecommendationRequestStatus status, List<RecommendationResult> results) {
    }

    private RecommendationResult resultFor(Offer offer, CostEstimateResponse cost,
                                             RecommendationResultStatus status, Instant recordedAt) {
        RecommendationResult result = new RecommendationResult();
        result.setOfferId(offer.getId());
        result.setGpuModelName(offer.getGpuModelName());
        result.setGpuCount(offer.getGpuCount());
        result.setConfiguration(offer.getConfiguration());
        result.setQuoteId(offer.getLatestQuote().getId());
        result.setEstimatedTotalCost(cost.estimatedTotalCost());
        result.setCurrency(cost.currency());
        result.setStatus(status);
        result.setRecordedAt(recordedAt);
        return result;
    }
}
