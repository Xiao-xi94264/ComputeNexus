package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 选型需求里以 JSON 文本保存的字段（必须满足的条件、排序偏好、追问的回答内容）的读取。
 *
 * <p>解析失败说明库内记录已损坏，不属入参错误：按服务端故障返回统一错误体，
 * 并且不在消息中回显记录内容。
 */
final class RecommendationStoredJson {

    private RecommendationStoredJson() {
    }

    /**
     * 读取一段已保存的 JSON 文本。
     *
     * @param raw       库内文本，可为空
     * @param requestId 选型需求编号，只用于错误消息定位
     * @param label     字段的中文说明，用于错误消息
     * @return 还原后的结构；文本为空时返回 {@code null}
     */
    static JsonNode read(ObjectMapper objectMapper, String raw, long requestId, String label) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return objectMapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(raw);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "选型需求 " + requestId + " 的" + label + "无法解析");
        }
    }
}
