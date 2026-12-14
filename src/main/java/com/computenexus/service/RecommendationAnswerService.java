package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ClarificationKind;
import com.computenexus.domain.RecommendationClarification;
import com.computenexus.domain.RecommendationRequest;
import com.computenexus.domain.RecommendationRequestStatus;
import com.computenexus.domain.RecommendationResult;
import com.computenexus.dto.RecommendationAnswerRequest;
import com.computenexus.mapper.RecommendationClarificationRepository;
import com.computenexus.mapper.RecommendationRequestRepository;
import com.computenexus.mapper.RecommendationRequestWriteRepository;
import com.computenexus.mapper.RecommendationResultRepository;
import com.computenexus.service.RecommendationAnswerParser.AcceptedAnswer;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 接受本人对一条追问的回答：在同一次事务里保存回答、更新条件并重新判断。
 *
 * <p>顺序与失败口径：
 *
 * <ol>
 *   <li>身份由入口保证；需求按「编号 + 所属账号」读取，不可见即 404 {@code DEMAND_NOT_FOUND}；</li>
 *   <li>只有待补充状态接受回答，已回答的追问不接受第二次回答，两者都是 409
 *       {@code INVALID_TRANSITION}；</li>
 *   <li>回答内容按追问类型校验，不成立即 422 {@code INVALID_ANSWER}；</li>
 *   <li>回答只写一次：库内按「仍待回答」条件更新，并发重复回答只有一次写入成功。</li>
 * </ol>
 *
 * <p>重新判断复用 {@link RecommendationScreeningService}：仍缺关键信息时保持待补充，并为缺失项
 * 保存下一项追问；信息足够时按用户已明确的必须条件与预算筛选。用户已明确的必须条件、排序偏好
 * 与预算原样保留，只有本次回答的那一项被补上。任何一步抛出异常都会回滚本次事务，因此原条件、
 * 原追问与原结果在失败后保持不变（不做流转移，也不改写已有结果）。
 *
 * <p>待补充状态的需求没有推荐结果：创建时只在信息足够时写入结果，本类也只在本次重新判断
 * 转为有匹配方案或无匹配方案时写入，因此不需要清理旧结果。
 */
@Service
public class RecommendationAnswerService {

    private final RecommendationRequestRepository recommendationRequestRepository;

    private final RecommendationRequestWriteRepository recommendationRequestWriteRepository;

    private final RecommendationClarificationRepository recommendationClarificationRepository;

    private final RecommendationClarificationService recommendationClarificationService;

    private final RecommendationScreeningService recommendationScreeningService;

    private final RecommendationAnswerParser recommendationAnswerParser;

    private final RecommendationResultRepository recommendationResultRepository;

    private final ObjectMapper objectMapper;

    private final ClockProvider clockProvider;

    public RecommendationAnswerService(RecommendationRequestRepository recommendationRequestRepository,
                                       RecommendationRequestWriteRepository recommendationRequestWriteRepository,
                                       RecommendationClarificationRepository recommendationClarificationRepository,
                                       RecommendationClarificationService recommendationClarificationService,
                                       RecommendationScreeningService recommendationScreeningService,
                                       RecommendationAnswerParser recommendationAnswerParser,
                                       RecommendationResultRepository recommendationResultRepository,
                                       ObjectMapper objectMapper,
                                       ClockProvider clockProvider) {
        this.recommendationRequestRepository = recommendationRequestRepository;
        this.recommendationRequestWriteRepository = recommendationRequestWriteRepository;
        this.recommendationClarificationRepository = recommendationClarificationRepository;
        this.recommendationClarificationService = recommendationClarificationService;
        this.recommendationScreeningService = recommendationScreeningService;
        this.recommendationAnswerParser = recommendationAnswerParser;
        this.recommendationResultRepository = recommendationResultRepository;
        this.objectMapper = objectMapper;
        this.clockProvider = clockProvider;
    }

    /**
     * 接受一条回答并重新判断。
     *
     * @param requestId     路径中的需求编号；不可见一律 404
     * @param answerRequest 追问记录编号与回答内容
     * @param accountId     当前登录账号编号，只用于限定范围，不能由请求指定
     * @return 被回答的选型需求编号；回查由 4-1 的读取入口负责
     * @throws BizException 需求不可见、状态不接受回答、追问已有回答、回答内容不成立时抛出
     */
    @Transactional
    public long accept(String requestId, RecommendationAnswerRequest answerRequest, long accountId) {
        long id = RecommendationRequestIds.requireVisible(requestId);
        RecommendationRequest request = recommendationRequestRepository.findByIdAndAccountId(id, accountId)
                .orElseThrow(RecommendationRequestIds::demandNotFound);
        if (request.getStatus() != RecommendationRequestStatus.PENDING_INPUT) {
            throw new BizException(ErrorCode.DEMAND_INVALID_TRANSITION,
                    "选型需求当前状态不接受回答");
        }
        long questionId = requireQuestionId(answerRequest);
        RecommendationClarification question = recommendationClarificationRepository
                .findByIdAndRequestId(questionId, id)
                .orElseThrow(() -> new BizException(ErrorCode.DEMAND_INVALID_ANSWER,
                        "追问记录不存在或不属于该选型需求"));
        if (!question.isAwaitingAnswer()) {
            throw alreadyAnswered();
        }

        AcceptedAnswer accepted = recommendationAnswerParser.parse(question.getQuestionKind(),
                answerRequest.getAnswer());
        Instant now = clockProvider.now();
        // 回答只写一次：仍待回答时才写入，重复或并发回答的第二笔在此失败。
        if (recommendationClarificationRepository.recordAnswer(questionId, accepted.answerJson(), now) == 0) {
            throw alreadyAnswered();
        }

        applyAnswer(request, accepted);
        rejudge(request, now);
        recommendationRequestWriteRepository.updateInputAndStatus(request);
        return id;
    }

    /**
     * 把本次回答补到需求上；未回答的那一项保持原值。
     */
    private void applyAnswer(RecommendationRequest request, AcceptedAnswer accepted) {
        if (accepted.rentalDurationHours() != null) {
            request.setRentalDurationHours(accepted.rentalDurationHours());
        }
        if (accepted.budgetAmount() != null) {
            request.setBudgetAmount(accepted.budgetAmount());
            request.setCurrency(accepted.currency());
        }
    }

    /**
     * 按补充后的条件重新判断：仍缺关键信息保持待补充并给出下一项追问，否则重新筛选。
     */
    private void rejudge(RecommendationRequest request, Instant recordedAt) {
        List<ClarificationKind> missing = request.missingKeyInputs();
        if (!missing.isEmpty()) {
            request.setStatus(RecommendationRequestStatus.PENDING_INPUT);
            recommendationClarificationService.ensureQuestions(request, recordedAt);
            return;
        }
        List<RecommendationResult> results = recommendationScreeningService.screen(
                request.getRentalDurationHours(), request.getBudgetAmount(), request.getCurrency(),
                conditionsOf(request), preferencesOf(request), recordedAt);
        request.setStatus(results.isEmpty()
                ? RecommendationRequestStatus.NO_MATCH
                : RecommendationRequestStatus.MATCHED);
        for (RecommendationResult result : results) {
            result.setRecommendationRequestId(request.getId());
            recommendationResultRepository.insert(result);
        }
    }

    /**
     * 读取用户已保存的必须条件：筛选只读其语义，不改写原结构。
     */
    private RecommendationConditions conditionsOf(RecommendationRequest request) {
        return RecommendationConditions.parse(RecommendationStoredJson.read(objectMapper,
                request.getMustSatisfyConditions(), request.getId(), "条件或偏好"));
    }

    private RecommendationSortPreferences preferencesOf(RecommendationRequest request) {
        var stored = RecommendationStoredJson.read(objectMapper, request.getSortPreferences(), request.getId(), "排序偏好");
        try {
            return RecommendationSortPreferences.parse(stored);
        } catch (BizException e) {
            // 4-3 之前允许保存任意 JSON 偏好，旧请求仍可完成追问。
            return RecommendationSortPreferences.parse(null);
        }
    }

    private long requireQuestionId(RecommendationAnswerRequest answerRequest) {
        Long questionId = answerRequest == null ? null : answerRequest.getQuestionId();
        if (questionId == null || questionId < 1) {
            throw new BizException(ErrorCode.DEMAND_INVALID_ANSWER, "追问记录编号必须是正整数");
        }
        return questionId;
    }

    private BizException alreadyAnswered() {
        return new BizException(ErrorCode.DEMAND_INVALID_TRANSITION, "该追问已有有效回答");
    }
}
