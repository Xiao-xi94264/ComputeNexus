package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Offer;
import com.computenexus.domain.QuoteStatus;
import com.computenexus.dto.CostEstimateRequest;
import com.computenexus.dto.CostEstimateResponse;
import com.computenexus.dto.OfferComparisonItem;
import com.computenexus.dto.OfferComparisonRequest;
import com.computenexus.dto.OfferComparisonResponse;
import com.computenexus.dto.PriceRankingEntry;
import com.computenexus.dto.PriceRankingGroup;
import com.computenexus.dto.RequirementMatchView;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 方案对比：一次请求并排展示去重后的方案配置、费用结果、默认价格排名与预算符合标记。
 *
 * <p>公开接口，不判断调用者身份。方案读取、编号校验与报价状态判定复用
 * {@link OfferQueryService} 与 {@link CostEstimateService} 的公开读路径，
 * 保证与费用估算相同的 404 / INVALID_INPUT 口径。规格第 5 节：先检查请求中的
 * 方案编号至多 20 条，再按编号去重，重复编号只展示一次并保持首次出现顺序；
 * 对比结果在本次请求中计算，不改变方案或报价。
 *
 * <p>用户明确提出的 CPU、内存、存储最低要求的匹配口径为已确认结论：方案的
 * {@code configuration} 是自由文本（库内实测「64 vCPU / 512GB / 2TB NVMe」等
 * 多种写法并存），无结构化配套参数、单位与比较口径，因此本票不解析自由文本做
 * 数值匹配，每项匹配结果一律 {@link RequirementMatchView#RESULT_UNDETERMINED}
 * （无法判定），不计达标也不计不达标，要求原文回显供并排查看。结构化配套参数
 * 属算力租赁方案功能的后续演进，不属本票范围。
 *
 * <p>默认价格排名（04 票，ADR 0006–0008、0010）：只在同 GPU 型号、同卡数、
 * 同币种的可比范围内排名，组内按预计总费用升序、同价按方案编号升序稳定排序。
 * 只有报价有效且预计总费用完整的方案参与排名；缺费、待核验与历史报价保留在
 * 对比列表中展示，但不获得默认价格名次。组间顺序按对比列表首次出现顺序保持稳定。
 * 用户明确的配套要求匹配结果一律无法判定，无法判定不计达标也不计不达标，
 * 经用户确认不影响默认排名资格。
 *
 * <p>预算筛选（05 票）使用本次输入的预算金额与币种：两者必须成对出现且金额大于 0，
 * 否则返回 {@link ErrorCode#INVALID_INPUT}。只比较同币种、有效报价且预计总费用完整
 * （{@code estimatedTotalCost} 非空，即报价有效且时长、用量、计费明细齐全）的方案，
 * 预计总费用小于或等于预算标记符合（{@code withinBudget=true}），超过预算标记不符合；
 * 缺费、待核验、历史报价或币种不同的方案保留原展示并省略该标记。不做汇率换算，
 * 不读取团队预算。配套要求匹配结果为 UNDETERMINED 不影响预算筛选资格（已确认口径）。
 */
@Service
public class OfferComparisonService {

    /** 规格第 5 节：每次对比至多 20 条方案编号，超限返回 INVALID_INPUT。 */
    static final int MAX_COMPARISON_SIZE = 20;

    private static final String EMPTY_OFFER_IDS_MESSAGE = "方案编号列表不能为空";

    private static final String TOO_MANY_OFFERS_MESSAGE = "一次对比至多 20 条方案编号";

    private static final String BUDGET_PAIR_MESSAGE = "预算金额与币种必须同时提供";

    private static final String BUDGET_AMOUNT_MESSAGE = "预算金额必须大于 0";

    private static final String BUDGET_CURRENCY_MESSAGE = "预算币种不能为空白";

    private final OfferQueryService offerQueryService;

    private final CostEstimateService costEstimateService;

    public OfferComparisonService(OfferQueryService offerQueryService, CostEstimateService costEstimateService) {
        this.offerQueryService = offerQueryService;
        this.costEstimateService = costEstimateService;
    }

    /**
     * 对比指定方案：校验数量、去重并逐条组装配置、匹配结果、费用结果和预算符合标记，并计算分组价格排名。
     *
     * @param request 对比请求，编号列表必填
     * @throws BizException 编号列表为空或超过 20 条、预算金额与币种不成对、金额非正或
     *                      币种空白返回 {@link ErrorCode#INVALID_INPUT}；单个编号非法或
     *                      不存在的错误码与费用估算一致（404 / OFFER_NOT_FOUND 等）
     */
    public OfferComparisonResponse compare(OfferComparisonRequest request) {
        List<String> offerIds = request == null ? null : request.getOfferIds();
        if (offerIds == null || offerIds.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_INPUT, EMPTY_OFFER_IDS_MESSAGE);
        }
        // 规格口径：先检查数量，再按编号去重；21 个原始编号即使含重复也超限。
        if (offerIds.size() > MAX_COMPARISON_SIZE) {
            throw new BizException(ErrorCode.INVALID_INPUT, TOO_MANY_OFFERS_MESSAGE);
        }
        BigDecimal budgetAmount = validateBudget(request);

        // 按解析后的编号去重，保持首次出现的顺序；非法编号在解析时即拒绝。
        Map<Long, String> uniqueIds = new LinkedHashMap<>();
        for (String offerId : offerIds) {
            long id = offerQueryService.parseOfferId(offerId);
            uniqueIds.putIfAbsent(id, offerId);
        }

        CostEstimateRequest costRequest = new CostEstimateRequest();
        costRequest.setDurationHours(request.getDurationHours());
        costRequest.setQuantity(request.getQuantity());

        List<OfferComparisonItem> items = new ArrayList<>();
        for (Long id : uniqueIds.keySet()) {
            items.add(toComparisonItem(id, request, costRequest, budgetAmount));
        }
        return new OfferComparisonResponse(items, priceRankings(items));
    }

    /**
     * 默认价格排名：按 GPU 型号、卡数、币种划分可比范围，组内按预计总费用升序、
     * 同价按方案编号升序稳定排序（规格第 5 节）；组间按对比列表首次出现顺序。
     * 只有可完整计算的有效报价参与排名（规格第 2 节）：预计总费用为空或报价
     * 状态不是有效的方案——缺费、待核验报价、历史报价（ADR 0008、0010）——
     * 不参与排名，仅在对比列表中展示。
     */
    private List<PriceRankingGroup> priceRankings(List<OfferComparisonItem> items) {
        Map<GroupKey, List<OfferComparisonItem>> groups = new LinkedHashMap<>();
        for (OfferComparisonItem item : items) {
            CostEstimateResponse cost = item.cost();
            if (cost == null || cost.estimatedTotalCost() == null || cost.currency() == null) {
                continue;
            }
            // 显式校验报价状态：不依赖「非有效报价必无预计总费用」的隐式耦合。
            if (cost.quoteStatus() != QuoteStatus.VALID) {
                continue;
            }
            groups.computeIfAbsent(
                    new GroupKey(item.gpuModelName(), item.gpuCount(), cost.currency()),
                    key -> new ArrayList<>()).add(item);
        }

        List<PriceRankingGroup> rankings = new ArrayList<>();
        for (List<OfferComparisonItem> members : groups.values()) {
            OfferComparisonItem head = members.get(0);
            List<PriceRankingEntry> entries = members.stream()
                    .map(item -> new PriceRankingEntry(item.offerId(), item.cost().estimatedTotalCost()))
                    .sorted(Comparator.comparing(PriceRankingEntry::estimatedTotalCost)
                            .thenComparing(PriceRankingEntry::offerId))
                    .toList();
            rankings.add(new PriceRankingGroup(head.gpuModelName(), head.gpuCount(),
                    head.cost().currency(), entries));
        }
        return rankings;
    }

    /** 可比范围组键：同 GPU 型号、同卡数、同币种（ADR 0006）。 */
    private record GroupKey(String gpuModelName, int gpuCount, String currency) {
    }

    private OfferComparisonItem toComparisonItem(long offerId, OfferComparisonRequest request,
                                                 CostEstimateRequest costRequest, BigDecimal budgetAmount) {
        // 复用费用估算入口：编号非法、方案不存在、非法用量的错误码与 01、02 票完全一致。
        CostEstimateResponse cost = costEstimateService.estimate(String.valueOf(offerId), costRequest);
        Offer offer = offerQueryService.getPublicOffer(String.valueOf(offerId));
        return new OfferComparisonItem(offer.getId(), offer.getPlatformName(), offer.getGpuModelName(),
                offer.getGpuCount(), offer.getConfiguration(), offer.getEntryStatus(),
                offerQueryService.publicRentalEntryUrl(offer), requirementMatches(request.getRequiredConditions()),
                cost, withinBudget(cost, budgetAmount, request.getBudgetCurrency()));
    }

    /**
     * 预算入参校验（已确认口径）：金额与币种必须成对出现，金额大于 0，币种非空白。
     * 未提供任何预算入参时返回 {@code null}，本次对比不做预算筛选。
     */
    private BigDecimal validateBudget(OfferComparisonRequest request) {
        BigDecimal budgetAmount = request.getBudgetAmount();
        String budgetCurrency = request.getBudgetCurrency();
        if ((budgetAmount == null) != (budgetCurrency == null)) {
            throw new BizException(ErrorCode.INVALID_INPUT, BUDGET_PAIR_MESSAGE);
        }
        if (budgetAmount == null) {
            return null;
        }
        if (budgetAmount.signum() <= 0) {
            throw new BizException(ErrorCode.INVALID_INPUT, BUDGET_AMOUNT_MESSAGE);
        }
        if (budgetCurrency.isBlank()) {
            throw new BizException(ErrorCode.INVALID_INPUT, BUDGET_CURRENCY_MESSAGE);
        }
        return budgetAmount;
    }

    /**
     * 预算符合判断：只比较同币种且预计总费用完整（报价有效、时长用量计费明细齐全）
     * 的方案；预计总费用小于或等于预算为符合，超过为不符合。缺费、待核验、历史报价
     * 或币种不同的方案返回 {@code null}，响应省略该标记。不做汇率换算。
     * 币种按规格「同币种」口径取去除首尾空白后的精确相等，不做大小写或换算归一。
     */
    private Boolean withinBudget(CostEstimateResponse cost, BigDecimal budgetAmount, String budgetCurrency) {
        if (budgetAmount == null || cost.estimatedTotalCost() == null || cost.currency() == null) {
            return null;
        }
        if (!cost.currency().trim().equals(budgetCurrency.trim())) {
            return null;
        }
        return cost.estimatedTotalCost().compareTo(budgetAmount) <= 0;
    }

    /**
     * 用户提出的最低要求的匹配结果：configuration 为自由文本，一律无法判定（已确认口径）。
     * 未提出任何要求或要求均为空白时返回 {@code null}，响应省略该字段。
     */
    private List<RequirementMatchView> requirementMatches(OfferComparisonRequest.RequiredConditions conditions) {
        if (conditions == null) {
            return null;
        }
        List<RequirementMatchView> matches = new ArrayList<>();
        addRequirementMatch(matches, "CPU", conditions.getMinCpu());
        addRequirementMatch(matches, "内存", conditions.getMinMemory());
        addRequirementMatch(matches, "存储", conditions.getMinStorage());
        return matches.isEmpty() ? null : matches;
    }

    private void addRequirementMatch(List<RequirementMatchView> matches, String condition, String requested) {
        if (requested == null || requested.isBlank()) {
            return;
        }
        matches.add(new RequirementMatchView(condition, requested.trim(), RequirementMatchView.RESULT_UNDETERMINED));
    }
}
