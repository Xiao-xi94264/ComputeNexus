package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;

import java.math.BigDecimal;

/**
 * 选型需求中租用时长、预算金额与币种的口径与列宽校验，创建需求与接受回答共用。
 *
 * <p>校验失败按调用方给定的错误码返回：创建需求用 400 {@code INVALID_INPUT}，回答用
 * 422 {@code INVALID_ANSWER}，两者口径相同、错误码不同。金额与币种是否成对出现由创建需求
 * 自己判断，本类只校验单个值。
 */
final class RecommendationInputRules {

    /** 租用时长列宽 {@code DECIMAL(10, 2)}：最多两位小数、整数部分最多八位。 */
    private static final int DURATION_SCALE = 2;

    private static final int DURATION_INTEGER_DIGITS = 8;

    /** 预算金额列宽 {@code DECIMAL(12, 2)}：整数部分最多十位。 */
    private static final int BUDGET_INTEGER_DIGITS = 10;

    private RecommendationInputRules() {
    }

    /**
     * 校验租用时长：大于 0、最多两位小数，且能完整保存到库内列宽。
     */
    static BigDecimal requireDuration(BigDecimal durationHours, ErrorCode errorCode) {
        if (durationHours.signum() <= 0) {
            throw new BizException(errorCode, "租用时长必须大于 0");
        }
        if (durationHours.scale() > DURATION_SCALE) {
            throw new BizException(errorCode, "租用时长最多保留两位小数");
        }
        if (!fits(durationHours, DURATION_INTEGER_DIGITS)) {
            throw new BizException(errorCode, "租用时长超出可保存范围");
        }
        return durationHours;
    }

    /**
     * 校验预算金额：大于 0 且能完整保存到库内列宽，避免库内静默四舍五入。
     */
    static BigDecimal requireBudgetAmount(BigDecimal amount, ErrorCode errorCode) {
        if (amount.signum() <= 0) {
            throw new BizException(errorCode, "预算金额必须大于 0");
        }
        if (!fits(amount, BUDGET_INTEGER_DIGITS)) {
            throw new BizException(errorCode, "预算金额超出可保存范围");
        }
        return amount;
    }

    /**
     * 校验预算币种：非空白，并按去除首尾空白后保存。
     */
    static String requireCurrency(String currency, ErrorCode errorCode) {
        if (currency == null || currency.isBlank()) {
            throw new BizException(errorCode, "预算币种不能为空白");
        }
        return currency.trim();
    }

    /**
     * 金额是否能完整保存到对应 {@code DECIMAL} 列：整数部分位数不超过列宽允许的位数。
     */
    private static boolean fits(BigDecimal value, int integerDigits) {
        return (long) value.precision() - value.scale() <= integerDigits;
    }
}
