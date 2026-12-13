package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.RecommendationRequest;
import com.computenexus.dto.RecommendationRequestDetail;
import com.computenexus.dto.RecommendationResultView;
import com.computenexus.mapper.RecommendationRequestRepository;
import com.computenexus.mapper.RecommendationResultRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 选型需求本人查询：返回已保存的条件、状态与本次筛选结果。
 *
 * <p>查询始终同时限定需求编号与所属账号：编号存在但不属于当前账号时与编号不存在返回同一结果，
 * 调用方无法据响应区分两种情况。管理员身份不参与判定，也不扩大查询范围。
 *
 * <p>本票只读取已保存的记录：条件与偏好按写入时的结构返回，推荐结果按保存顺序返回。
 * 入口地址只在当前仍已确认可用时给出，入口后来失效时只返回状态本身（沿用公开查询口径）。
 */
@Service
public class RecommendationRequestQueryService {

    private static final String DEMAND_NOT_FOUND_MESSAGE = "选型需求不存在";

    private final RecommendationRequestRepository recommendationRequestRepository;

    private final RecommendationResultRepository recommendationResultRepository;

    private final OfferQueryService offerQueryService;

    private final ObjectMapper objectMapper;

    public RecommendationRequestQueryService(RecommendationRequestRepository recommendationRequestRepository,
                                            RecommendationResultRepository recommendationResultRepository,
                                            OfferQueryService offerQueryService,
                                            ObjectMapper objectMapper) {
        this.recommendationRequestRepository = recommendationRequestRepository;
        this.recommendationResultRepository = recommendationResultRepository;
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
    public RecommendationRequestDetail getOwnRequest(String requestId, long accountId) {
        long id = parseRequestId(requestId);
        RecommendationRequest request = recommendationRequestRepository.findByIdAndAccountId(id, accountId)
                .orElseThrow(() -> new BizException(ErrorCode.DEMAND_NOT_FOUND, DEMAND_NOT_FOUND_MESSAGE));
        return toDetail(request);
    }

    /**
     * 组装详情：条件与偏好还原为 JSON 结构，推荐结果附带方案展示字段与入口可见性。
     */
    private RecommendationRequestDetail toDetail(RecommendationRequest request) {
        List<RecommendationResultView> results = recommendationResultRepository
                .findByRequestId(request.getId())
                .stream()
                .map(result -> new RecommendationResultView(result.getId(), result.getOfferId(),
                        result.getGpuModelName(), result.getGpuCount(), result.getConfiguration(),
                        result.getEstimatedTotalCost(), result.getCurrency(), result.getStatus(),
                        result.getEntryStatus(),
                        offerQueryService.publicRentalEntryUrl(result.getEntryStatus(),
                                result.getRentalEntryUrl()),
                        result.getRecordedAt(),
                        readJson(result.getSortBasis(), request.getId(), "排序依据")))
                .toList();
        return new RecommendationRequestDetail(request.getId(), request.getContent(), request.getStatus(),
                readJson(request.getMustSatisfyConditions(), request.getId(), "条件"),
                readJson(request.getSortPreferences(), request.getId(), "偏好"),
                request.getRentalDurationHours(), request.getBudgetAmount(), request.getCurrency(),
                request.getRecordedAt(), results);
    }

    private long parseRequestId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw demandNotFound();
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw demandNotFound();
        }
        if (value < 1) {
            throw demandNotFound();
        }
        return value;
    }

    /**
     * 条件、偏好与排序依据以 JSON 文本保存，读取时还原结构。解析失败说明库内记录已损坏，
     * 不属入参错误，因此按服务端故障返回统一错误体，并且不在消息中回显记录内容。
     */
    private JsonNode readJson(String raw, Long requestId, String label) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(raw);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "选型需求 " + requestId + " 的" + label + "无法解析");
        }
    }

    private BizException demandNotFound() {
        return new BizException(ErrorCode.DEMAND_NOT_FOUND, DEMAND_NOT_FOUND_MESSAGE);
    }
}
