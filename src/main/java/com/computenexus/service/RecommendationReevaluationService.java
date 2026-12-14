package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.domain.RecommendationRequest;
import com.computenexus.domain.RecommendationRequestStatus;
import com.computenexus.domain.RecommendationResult;
import com.computenexus.mapper.RecommendationResultRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.time.Instant;

/** 回答追问与确认条件变更共用的重新判断流程。 */
@Service
class RecommendationReevaluationService {

    private final RecommendationClarificationService recommendationClarificationService;

    private final RecommendationScreeningService recommendationScreeningService;

    private final RecommendationResultRepository recommendationResultRepository;

    private final ObjectMapper objectMapper;

    RecommendationReevaluationService(RecommendationClarificationService recommendationClarificationService,
                                      RecommendationScreeningService recommendationScreeningService,
                                      RecommendationResultRepository recommendationResultRepository,
                                      ObjectMapper objectMapper) {
        this.recommendationClarificationService = recommendationClarificationService;
        this.recommendationScreeningService = recommendationScreeningService;
        this.recommendationResultRepository = recommendationResultRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * 按补充后的条件重新判断：仍缺关键信息保持待补充并给出下一项追问，否则重新筛选。
     */
    void reevaluate(RecommendationRequest request, Instant recordedAt) {
        if (!request.missingKeyInputs().isEmpty()) {
            request.setStatus(RecommendationRequestStatus.PENDING_INPUT);
            recommendationClarificationService.ensureQuestions(request, recordedAt);
            return;
        }
        var screening = recommendationScreeningService.screen(
                request.getRentalDurationHours(), request.getBudgetAmount(), request.getCurrency(),
                conditionsOf(request), preferencesOf(request), recordedAt);
        request.setStatus(screening.status());
        for (RecommendationResult result : screening.results()) {
            result.setRecommendationRequestId(request.getId());
            recommendationResultRepository.insert(result, request.getRevision());
        }
    }

    /**
     * 读取用户已保存的必须条件：筛选只读其语义，不改写原结构。
     */
    private RecommendationConditions conditionsOf(RecommendationRequest request) {
        return RecommendationConditions.parse(RecommendationStoredJson.read(objectMapper,
                request.getMustSatisfyConditions(), request.getId(), "必须满足的条件"));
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
}
