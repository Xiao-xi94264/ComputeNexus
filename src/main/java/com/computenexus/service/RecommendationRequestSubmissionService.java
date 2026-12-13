package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Offer;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.QuoteStatus;
import com.computenexus.domain.RecommendationRequest;
import com.computenexus.domain.RecommendationRequestStatus;
import com.computenexus.domain.RecommendationResult;
import com.computenexus.domain.RecommendationResultStatus;
import com.computenexus.dto.CostEstimateRequest;
import com.computenexus.dto.CostEstimateResponse;
import com.computenexus.dto.RecommendationRequestSubmission;
import com.computenexus.mapper.OfferRepository;
import com.computenexus.mapper.RecommendationRequestWriteRepository;
import com.computenexus.mapper.RecommendationResultRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 发起选型需求：保存本人条件，并按必须条件与预算筛出本次推荐结果。
 *
 * <p>筛选口径（02 票确认，ADR 0012、0010 与比价规格 05 票）：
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
 * <p>缺少租用时长或预算金额与币种时无法判断预计总费用与预算，按待补充保存，不产生结果；
 * 对应追问与回答由 04 票实现。03 票起排序偏好按用户确认的优先顺序逐项比较
 * （{@link RecommendationSortPreferences}，发起选型与 04 票补答后的重新筛选共用同一实现）：
 * 费用偏好只在同币种内比较，同序位按方案编号升序稳定排列；排序不改变上述候选资格，
 * 并在每行结果上写入排序依据。
 */
@Service
public class RecommendationRequestSubmissionService {

    /** 需求内容列宽与入参上限（V7 的 {@code content VARCHAR(2000)}）。 */
    static final int MAX_CONTENT_LENGTH = 2000;

    /** 必须满足的条件列宽与入参上限（V7 的 {@code must_satisfy_conditions VARCHAR(2000)}）。 */
    static final int MAX_CONDITIONS_LENGTH = 2000;

    /** 排序偏好列宽与入参上限（V7 的 {@code sort_preferences VARCHAR(1000)}）。 */
    static final int MAX_SORT_PREFERENCES_LENGTH = 1000;

    /** 租用时长列宽 {@code DECIMAL(10, 2)}：最多两位小数、整数部分最多八位。 */
    private static final int DURATION_SCALE = 2;

    private static final int DURATION_INTEGER_DIGITS = 8;

    /** 预算金额列宽 {@code DECIMAL(12, 2)}：整数部分最多十位。 */
    private static final int BUDGET_INTEGER_DIGITS = 10;

    private final RecommendationRequestWriteRepository recommendationRequestWriteRepository;

    private final RecommendationResultRepository recommendationResultRepository;

    private final OfferRepository offerRepository;

    private final CostEstimateService costEstimateService;

    private final ClockProvider clockProvider;

    private final ObjectMapper objectMapper;

    public RecommendationRequestSubmissionService(
            RecommendationRequestWriteRepository recommendationRequestWriteRepository,
            RecommendationResultRepository recommendationResultRepository,
            OfferRepository offerRepository,
            CostEstimateService costEstimateService,
            ClockProvider clockProvider,
            ObjectMapper objectMapper) {
        this.recommendationRequestWriteRepository = recommendationRequestWriteRepository;
        this.recommendationResultRepository = recommendationResultRepository;
        this.offerRepository = offerRepository;
        this.costEstimateService = costEstimateService;
        this.clockProvider = clockProvider;
        this.objectMapper = objectMapper;
    }

    /**
     * 保存当前账号的选型需求并按必须条件与预算筛选，返回新需求编号。
     *
     * @param submission 提交内容
     * @param accountId  当前登录账号，只用于记录归属，不能由请求指定
     * @return 新选型需求编号；本人回查由 4-1 的读取入口负责
     * @throws BizException 入参不合法返回 {@link ErrorCode#INVALID_INPUT}
     */
    @Transactional
    public long submit(RecommendationRequestSubmission submission, long accountId) {
        String content = requireContent(submission.getContent());
        RecommendationConditions conditions = RecommendationConditions.parse(submission.getMustSatisfyConditions());
        RecommendationSortPreferences preferences =
                RecommendationSortPreferences.parse(submission.getSortPreferences());
        String conditionsJson = jsonWithin(submission.getMustSatisfyConditions(),
                MAX_CONDITIONS_LENGTH, "必须满足的条件");
        String preferencesJson = jsonWithin(submission.getSortPreferences(),
                MAX_SORT_PREFERENCES_LENGTH, "排序偏好");
        ValidatedInput input = validateBudget(submission);

        RecommendationRequest request = new RecommendationRequest();
        request.setAccountId(accountId);
        request.setContent(content);
        request.setMustSatisfyConditions(conditionsJson);
        request.setSortPreferences(preferencesJson);
        request.setRentalDurationHours(input.rentalDurationHours());
        request.setBudgetAmount(input.amount());
        request.setCurrency(input.currency());
        Instant recordedAt = clockProvider.now();
        request.setRecordedAt(recordedAt);

        List<RecommendationResult> results;
        if (input.rentalDurationHours() == null || input.amount() == null) {
            // 缺时长或预算：无法判断预计总费用与预算，按待补充保存，不产生结果。
            request.setStatus(RecommendationRequestStatus.PENDING_INPUT);
            results = List.of();
        } else {
            results = screen(input, conditions, preferences, recordedAt);
            request.setStatus(results.isEmpty()
                    ? RecommendationRequestStatus.NO_MATCH
                    : RecommendationRequestStatus.MATCHED);
        }

        long requestId = recommendationRequestWriteRepository.insert(request);
        for (RecommendationResult result : results) {
            result.setRecommendationRequestId(requestId);
            recommendationResultRepository.insert(result);
        }
        return requestId;
    }

    /**
     * 扫描全部方案，保留同时满足价格、费用、入口与必须条件的候选，并按排序偏好排列。
     *
     * <p>费用估算复用 01、02 票的 {@link CostEstimateService}（按卡默认取方案卡数）；
     * 报价状态由该服务按 {@link OfferQueryService#quoteStatus} 的同一时钟判定。
     * 筛选只决定哪些候选进入结果（02 票口径不变），顺序由
     * {@link RecommendationSortPreferences} 决定：费用偏好只比较同币种候选，
     * 同序位按方案编号升序；无偏好时保持方案编号升序。
     */
    private List<RecommendationResult> screen(ValidatedInput input, RecommendationConditions conditions,
                                              RecommendationSortPreferences preferences, Instant recordedAt) {
        CostEstimateRequest costRequest = new CostEstimateRequest();
        costRequest.setDurationHours(input.rentalDurationHours());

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
                    BudgetEligibility.withinBudget(cost, input.amount(), input.currency()))) {
                continue;
            }
            if (!conditions.confirmedSatisfiedBy(offer, cost, input.currency())) {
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

    private String requireContent(String content) {
        if (content == null || content.isBlank()) {
            throw invalid("需求内容不能为空白");
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw invalid("需求内容至多 " + MAX_CONTENT_LENGTH + " 个字符");
        }
        return content;
    }

    /**
     * 条件与偏好按用户提交的结构原样保存；超过列宽时拒绝，不静默截断或改写用户条件。
     */
    private String jsonWithin(JsonNode node, int maxLength, String label) {
        if (node == null || node.isNull()) {
            return null;
        }
        String json = node.toString();
        if (json.length() > maxLength) {
            throw invalid(label + "至多 " + maxLength + " 个字符");
        }
        return json;
    }

    /**
     * 预算入参校验（沿用 05 票已确认口径）：金额与币种必须成对出现，金额大于 0，币种非空白。
     * 金额与币种都未提供时本票按待补充处理，因此返回空的预算输入。
     */
    private ValidatedInput validateBudget(RecommendationRequestSubmission submission) {
        BigDecimal amount = submission.getBudgetAmount();
        String currency = submission.getCurrency();
        if ((amount == null) != (currency == null)) {
            throw invalid("预算金额与币种必须同时提供");
        }
        if (amount != null && amount.signum() <= 0) {
            throw invalid("预算金额必须大于 0");
        }
        if (currency != null && currency.isBlank()) {
            throw invalid("预算币种不能为空白");
        }
        if (amount != null && !fits(amount, BUDGET_INTEGER_DIGITS)) {
            throw invalid("预算金额超出可保存范围");
        }
        BigDecimal duration = submission.getRentalDurationHours();
        if (duration != null) {
            if (duration.signum() <= 0) {
                throw invalid("租用时长必须大于 0");
            }
            if (duration.scale() > DURATION_SCALE) {
                throw invalid("租用时长最多保留两位小数");
            }
            if (!fits(duration, DURATION_INTEGER_DIGITS)) {
                throw invalid("租用时长超出可保存范围");
            }
        }
        return new ValidatedInput(duration, amount, currency == null ? null : currency.trim());
    }

    /**
     * 金额是否能完整保存到对应 {@code DECIMAL} 列：整数部分位数不超过列宽允许的位数。
     */
    private boolean fits(BigDecimal value, int integerDigits) {
        return value.precision() - value.scale() <= integerDigits;
    }

    private BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }

    /** 已校验的预算输入：金额与币种同时为空表示用户尚未给出预算。 */
    private record ValidatedInput(BigDecimal rentalDurationHours, BigDecimal amount, String currency) {
    }
}
