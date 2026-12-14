package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ClarificationKind;
import com.computenexus.domain.RecommendationRequest;
import com.computenexus.domain.RecommendationRequestStatus;
import com.computenexus.domain.RecommendationResult;
import com.computenexus.dto.RecommendationRequestSubmission;
import com.computenexus.mapper.RecommendationRequestWriteRepository;
import com.computenexus.mapper.RecommendationResultRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 发起选型需求：保存本人条件，并按必须条件与预算筛出本次推荐结果。
 *
 * <p>筛选口径全部由 {@link RecommendationScreeningService} 提供：有效报价、完整预计总费用、
 * 官方租赁入口已确认可用、同币种且不超过预算，并已确认满足用户全部必须条件（ADR 0012、0010；
 * 见该类的逐条说明）。无法核实的必须条件不能作为达标证据，因此含这类条件时保留原条件但给出
 * 无匹配方案，不自动放宽、也不把未知当达标。
 *
 * <p>缺少租用时长或预算金额与币种时无法判断预计总费用与预算，按待补充保存，不产生结果，
 * 同时把缺失项保存为待回答的追问（{@link RecommendationClarificationService}），由本人回答后
 * 重新判断。待补充不展示小时价。筛选完成后按确认的排序偏好排列。
 */
@Service
public class RecommendationRequestSubmissionService {

    /** 需求内容列宽与入参上限（V7 的 {@code content VARCHAR(2000)}）。 */
    static final int MAX_CONTENT_LENGTH = 2000;

    /** 必须满足的条件列宽与入参上限（V7 的 {@code must_satisfy_conditions VARCHAR(2000)}）。 */
    static final int MAX_CONDITIONS_LENGTH = 2000;

    /** 排序偏好列宽与入参上限（V7 的 {@code sort_preferences VARCHAR(1000)}）。 */
    static final int MAX_SORT_PREFERENCES_LENGTH = 1000;

    private final RecommendationRequestWriteRepository recommendationRequestWriteRepository;

    private final RecommendationResultRepository recommendationResultRepository;

    private final RecommendationScreeningService recommendationScreeningService;

    private final RecommendationClarificationService recommendationClarificationService;

    private final ClockProvider clockProvider;

    public RecommendationRequestSubmissionService(
            RecommendationRequestWriteRepository recommendationRequestWriteRepository,
            RecommendationResultRepository recommendationResultRepository,
            RecommendationScreeningService recommendationScreeningService,
            RecommendationClarificationService recommendationClarificationService,
            ClockProvider clockProvider) {
        this.recommendationRequestWriteRepository = recommendationRequestWriteRepository;
        this.recommendationResultRepository = recommendationResultRepository;
        this.recommendationScreeningService = recommendationScreeningService;
        this.recommendationClarificationService = recommendationClarificationService;
        this.clockProvider = clockProvider;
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
        List<ClarificationKind> missingInputs = request.missingKeyInputs();
        if (!missingInputs.isEmpty()) {
            // 缺时长或预算：无法判断预计总费用与预算，按待补充保存，不产生结果。
            request.setStatus(RecommendationRequestStatus.PENDING_INPUT);
            results = List.of();
        } else {
            results = recommendationScreeningService.screen(input.rentalDurationHours(), input.amount(),
                    input.currency(), conditions, preferences, recordedAt);
            request.setStatus(results.isEmpty()
                    ? RecommendationRequestStatus.NO_MATCH
                    : RecommendationRequestStatus.MATCHED);
        }

        long requestId = recommendationRequestWriteRepository.insert(request);
        request.setId(requestId);
        for (RecommendationResult result : results) {
            result.setRecommendationRequestId(requestId);
            recommendationResultRepository.insert(result);
        }
        if (!missingInputs.isEmpty()) {
            // 待补充：缺失的关键信息在同一次请求里保存为追问，本人回答后重新判断。
            recommendationClarificationService.ensureQuestions(request, recordedAt);
        }
        return requestId;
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
     * 金额与币种都未提供时按待补充处理，因此返回空的预算输入。
     */
    private ValidatedInput validateBudget(RecommendationRequestSubmission submission) {
        BigDecimal amount = submission.getBudgetAmount();
        String currency = submission.getCurrency();
        if ((amount == null) != (currency == null)) {
            throw invalid("预算金额与币种必须同时提供");
        }
        if (amount != null) {
            RecommendationInputRules.requireBudgetAmount(amount, ErrorCode.INVALID_INPUT);
            RecommendationInputRules.requireCurrency(currency, ErrorCode.INVALID_INPUT);
        }
        BigDecimal duration = submission.getRentalDurationHours();
        if (duration != null) {
            RecommendationInputRules.requireDuration(duration, ErrorCode.INVALID_INPUT);
        }
        return new ValidatedInput(duration, amount, currency == null ? null : currency.trim());
    }

    private BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }

    /** 已校验的预算输入：金额与币种同时为空表示用户尚未给出预算。 */
    private record ValidatedInput(BigDecimal rentalDurationHours, BigDecimal amount, String currency) {
    }
}
