package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.RecommendationRequest;
import com.computenexus.dto.RecommendationRequestDetail;
import com.computenexus.mapper.RecommendationRequestRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

/**
 * 选型需求本人查询。
 *
 * <p>查询始终同时限定需求编号与所属账号：编号存在但不属于当前账号时与编号不存在返回同一结果，
 * 调用方无法据响应区分两种情况。管理员身份不参与判定，也不扩大查询范围。
 *
 * <p>本票只读取：条件与状态来自已保存的记录，条件的含义与筛选由 02、03、06 票实现。
 */
@Service
public class RecommendationRequestQueryService {

    private static final String DEMAND_NOT_FOUND_MESSAGE = "选型需求不存在";

    private final RecommendationRequestRepository recommendationRequestRepository;

    private final ObjectMapper objectMapper;

    public RecommendationRequestQueryService(RecommendationRequestRepository recommendationRequestRepository,
                                            ObjectMapper objectMapper) {
        this.recommendationRequestRepository = recommendationRequestRepository;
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
        return new RecommendationRequestDetail(request.getId(), request.getContent(), request.getStatus(),
                readJson(request.getMustSatisfyConditions(), request.getId()),
                readJson(request.getSortPreferences(), request.getId()),
                request.getRentalDurationHours(), request.getBudgetAmount(), request.getCurrency(),
                request.getRecordedAt());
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
     * 条件与偏好以 JSON 文本保存，读取时还原结构。解析失败说明库内记录已损坏，
     * 不属入参错误，因此按服务端故障返回统一错误体，并且不在消息中回显记录内容。
     */
    private JsonNode readJson(String raw, Long requestId) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(raw);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "选型需求 " + requestId + " 的条件或偏好无法解析");
        }
    }

    private BizException demandNotFound() {
        return new BizException(ErrorCode.DEMAND_NOT_FOUND, DEMAND_NOT_FOUND_MESSAGE);
    }
}
