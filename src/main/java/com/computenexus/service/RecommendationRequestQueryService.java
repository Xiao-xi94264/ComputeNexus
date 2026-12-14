package com.computenexus.service;

import com.computenexus.domain.RecommendationClarification;
import com.computenexus.domain.RecommendationRequest;
import com.computenexus.domain.RecommendationRequestStatus;
import com.computenexus.domain.RecommendationResultStatus;
import com.computenexus.dto.RecommendationClarificationView;
import com.computenexus.dto.RecommendationConstraintChangeView;
import com.computenexus.dto.RecommendationRequestDetail;
import com.computenexus.dto.RecommendationResultView;
import com.computenexus.mapper.RecommendationConstraintChangeRepository;
import com.computenexus.mapper.RecommendationRequestRepository;
import com.computenexus.mapper.RecommendationResultRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 选型需求本人查询：返回已保存的条件、状态、追问记录与本次筛选结果。
 *
 * <p>查询始终同时限定需求编号与所属账号：编号存在但不属于当前账号时与编号不存在返回同一结果，
 * 调用方无法据响应区分两种情况。管理员身份不参与判定，也不扩大查询范围。
 *
 * <p>本类只读取已保存的记录：条件、偏好与回答内容按写入时的结构返回，追问按提问顺序返回，
 * 推荐结果按保存顺序返回。入口地址只在当前仍已确认可用时给出，入口后来失效时只返回状态本身
 * （沿用公开查询口径）。
 */
@Service
public class RecommendationRequestQueryService {

    private final RecommendationRequestRepository recommendationRequestRepository;

    private final RecommendationClarificationService recommendationClarificationService;

    private final RecommendationResultRepository recommendationResultRepository;

    private final RecommendationConstraintChangeRepository constraintChangeRepository;

    private final OfferQueryService offerQueryService;

    private final ObjectMapper objectMapper;

    public RecommendationRequestQueryService(RecommendationRequestRepository recommendationRequestRepository,
                                             RecommendationClarificationService recommendationClarificationService,
                                             RecommendationResultRepository recommendationResultRepository,
                                             RecommendationConstraintChangeRepository constraintChangeRepository,
                                             OfferQueryService offerQueryService,
                                             ObjectMapper objectMapper) {
        this.recommendationRequestRepository = recommendationRequestRepository;
        this.recommendationClarificationService = recommendationClarificationService;
        this.recommendationResultRepository = recommendationResultRepository;
        this.constraintChangeRepository = constraintChangeRepository;
        this.offerQueryService = offerQueryService;
        this.objectMapper = objectMapper;
    }

    /**
     * 读取当前账号的一条选型需求。
     *
     * @param requestId 路径中的需求编号；非正整数一律按不可见处理
     * @param accountId 当前登录账号编号，只用于限定范围，不能由请求指定
     * @throws BizException 编号无法查看时返回 {@link ErrorCode#DEMAND_NOT_FOUND}
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RecommendationRequestDetail getOwnRequest(String requestId, long accountId) {
        long id = RecommendationRequestIds.requireVisible(requestId);
        RecommendationRequest request = recommendationRequestRepository.findByIdAndAccountId(id, accountId)
                .orElseThrow(RecommendationRequestIds::demandNotFound);
        return toDetail(request);
    }

    /**
     * 组装详情：条件与偏好还原为 JSON 结构，追问记录带本人回答，推荐结果附带方案展示字段与
     * 入口可见性。
     */
    private RecommendationRequestDetail toDetail(RecommendationRequest request) {
        long requestId = request.getId();
        List<RecommendationClarificationView> clarifications = clarificationsOf(requestId, request.getRevision());
        List<RecommendationResultView> results = resultsOf(requestId, request.getRevision());
        boolean noMatch = request.getStatus() == RecommendationRequestStatus.NO_MATCH;
        List<RecommendationResultView> alternatives = noMatch ? results.stream()
                .filter(result -> result.status() == RecommendationResultStatus.ALTERNATIVE)
                .toList() : null;
        return new RecommendationRequestDetail(request.getId(), request.getContent(), request.getStatus(),
                RecommendationStoredJson.read(objectMapper, request.getMustSatisfyConditions(),
                        request.getId(), "条件或偏好"),
                RecommendationStoredJson.read(objectMapper, request.getSortPreferences(),
                        request.getId(), "条件或偏好"),
                request.getRentalDurationHours(), request.getBudgetAmount(), request.getCurrency(),
                request.getRecordedAt(), clarifications, noMatch ? List.of() : results,
                alternatives, noMatch ? summarizeReasons(alternatives) : null,
                request.getRevision() == 0 ? null : historyOf(requestId));
    }

    private List<RecommendationClarificationView> clarificationsOf(long requestId, int revision) {
        return recommendationClarificationService.findByRequestIdAndRevision(requestId, revision).stream()
                .map(clarification -> clarificationView(clarification, requestId))
                .toList();
    }

    private List<RecommendationResultView> resultsOf(long requestId, int revision) {
        return recommendationResultRepository.findByRequestIdAndRevision(requestId, revision).stream()
                .map(result -> new RecommendationResultView(result.getId(), result.getOfferId(),
                        result.getGpuModelName(), result.getGpuCount(), result.getConfiguration(),
                        result.getEstimatedTotalCost(), result.getCurrency(), result.getStatus(),
                        result.getEntryStatus(),
                        offerQueryService.publicRentalEntryUrl(result.getEntryStatus(),
                                result.getRentalEntryUrl()),
                        result.getRecordedAt(),
                        RecommendationStoredJson.read(objectMapper, result.getSortBasis(), requestId, "排序依据"),
                        RecommendationStoredJson.read(objectMapper, result.getUnmetConditions(), requestId,
                                "未满足的条件")))
                .toList();
    }

    private List<RecommendationConstraintChangeView> historyOf(long requestId) {
        return constraintChangeRepository.findByRequestId(requestId).stream()
                .map(change -> {
                    int revision = change.previousRevision();
                    List<RecommendationResultView> alternatives = resultsOf(requestId, revision);
                    return new RecommendationConstraintChangeView(revision,
                            RecommendationStoredJson.read(objectMapper, change.previousConditions(), requestId,
                                    "变更前的必须满足的条件"),
                            change.previousRentalDurationHours(), change.previousBudgetAmount(), change.previousCurrency(),
                            RecommendationStoredJson.read(objectMapper, change.confirmedChanges(), requestId, "确认的条件变更"),
                            change.recordedAt(), clarificationsOf(requestId, revision), alternatives,
                            summarizeReasons(alternatives));
                })
                .toList();
    }

    private JsonNode summarizeReasons(List<RecommendationResultView> alternatives) {
        Set<JsonNode> reasons = new LinkedHashSet<>();
        for (RecommendationResultView alternative : alternatives) {
            for (JsonNode gap : alternative.unmetConditions()) {
                reasons.add(objectMapper.createObjectNode()
                        .put("field", gap.path("field").asText()).put("reason", gap.path("reason").asText()));
            }
        }
        if (reasons.isEmpty()) {
            reasons.add(objectMapper.createObjectNode().put("reason", "NO_COMPARABLE_ALTERNATIVE_RECORDED"));
        }
        return objectMapper.createArrayNode().addAll(reasons);
    }

    private RecommendationClarificationView clarificationView(RecommendationClarification clarification,
                                                              long requestId) {
        return new RecommendationClarificationView(clarification.getId(), clarification.getQuestionKind(),
                clarification.getQuestionContent(), clarification.getStatus(),
                RecommendationStoredJson.read(objectMapper, clarification.getAnswerContent(),
                        requestId, "回答内容"),
                clarification.getRecordedAt(), clarification.getAnsweredAt());
    }
}
