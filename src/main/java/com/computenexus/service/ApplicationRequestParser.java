package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import org.springframework.stereotype.Service;

/**
 * 算力申请与申请变更入参的编号解析口径：正整数校验与「按不可见处理」的统一在此。
 *
 * <p>提交、重提、决策、变更与查询入口共用同一份规则，避免各入口各写一份后口径漂移：
 * 编号缺失或非正整数返回 422 {@code INVALID_INPUT}（提交、重提的入参口径）；
 * 申请编号缺失、非正整数或记录不存在返回同一结果 404 {@code APPLICATION_NOT_FOUND}；
 * 变更编号的同类情形返回 404 {@code CHANGE_NOT_FOUND}。调用方因此无法据响应区分
 * 「编号非法」与「记录不存在或不可见」（规格第 4 节）。
 */
@Service
public class ApplicationRequestParser {

    private static final String APPLICATION_NOT_FOUND_MESSAGE = "算力申请不存在";

    private static final String CHANGE_NOT_FOUND_MESSAGE = "申请变更不存在";

    /**
     * 解析必须是正整数的入参编号。
     *
     * @param raw     请求中的原始文本
     * @param message 该字段非法时返回的原因
     * @throws BizException 缺失、非数字或小于 1 返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}
     */
    public long positive(String raw, String message) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(message);
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(message);
        }
        if (value < 1) {
            throw invalidInput(message);
        }
        return value;
    }

    /**
     * 解析路径中的算力申请编号：非法编号与不可见记录返回同一结果。
     *
     * @throws BizException 缺失、非数字或小于 1 返回 {@link ErrorCode#APPLICATION_NOT_FOUND}
     */
    public long applicationId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw applicationNotFound();
        }
        try {
            long value = Long.parseLong(raw.trim());
            if (value < 1) {
                throw applicationNotFound();
            }
            return value;
        } catch (NumberFormatException e) {
            throw applicationNotFound();
        }
    }

    /**
     * 「算力申请不存在」的统一结果：编号查不到记录或超出查看范围时使用，文案与状态码单点维护。
     */
    public BizException applicationNotFound() {
        return new BizException(ErrorCode.APPLICATION_NOT_FOUND, APPLICATION_NOT_FOUND_MESSAGE);
    }

    /**
     * 解析路径中的申请变更编号：非法编号与不存在的变更返回同一结果（规格第 4 节）。
     *
     * @throws BizException 缺失、非数字或小于 1 返回 {@link ErrorCode#CHANGE_NOT_FOUND}
     */
    public long changeId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw changeNotFound();
        }
        try {
            long value = Long.parseLong(raw.trim());
            if (value < 1) {
                throw changeNotFound();
            }
            return value;
        } catch (NumberFormatException e) {
            throw changeNotFound();
        }
    }

    /**
     * 「申请变更不存在」的统一结果：编号非法、查不到记录或不属于路径上的申请时使用。
     */
    public BizException changeNotFound() {
        return new BizException(ErrorCode.CHANGE_NOT_FOUND, CHANGE_NOT_FOUND_MESSAGE);
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.APPLICATION_INVALID_INPUT, message);
    }
}
