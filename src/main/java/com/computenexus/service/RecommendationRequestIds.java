package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;

/**
 * 选型需求编号的解析与「不可见」口径。
 *
 * <p>编号不存在、格式非法与非正整数一律按不可见处理，与「编号存在但不属于当前账号」
 * 返回同一状态码、错误码与消息，调用方无法据响应判断编号是否存在。创建、查询与回答
 * 三个入口共用本类，避免编号口径在三处漂移。
 */
final class RecommendationRequestIds {

    static final String DEMAND_NOT_FOUND_MESSAGE = "选型需求不存在";

    private RecommendationRequestIds() {
    }

    /**
     * 解析路径中的需求编号。
     *
     * @throws BizException 编号为空、非数字或非正整数时返回 {@link ErrorCode#DEMAND_NOT_FOUND}
     */
    static long requireVisible(String raw) {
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

    /** 编号无法查看时的统一异常。 */
    static BizException demandNotFound() {
        return new BizException(ErrorCode.DEMAND_NOT_FOUND, DEMAND_NOT_FOUND_MESSAGE);
    }
}
