package com.computenexus.common;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 预算金额口径。团队总预算与项目上限共用同一套规则，避免两处校验漂移：
 *
 * <ul>
 *   <li>金额保留小数点后两位（规格第 5 节），不四舍五入；
 *   <li>缺失、负数或超过两位小数统一 422 {@link ErrorCode#INVALID_AMOUNT}。
 * </ul>
 *
 * <p>币种规则不在此处：团队与所属项目共用团队已固定的币种，由团队预算与项目预算各自落库结构保证。
 */
public final class BudgetAmountRules {

    /** 金额在 {@code DECIMAL(14, 2)} 列上的小数位。 */
    private static final int AMOUNT_SCALE = 2;

    private BudgetAmountRules() {
    }

    /**
     * 校验并归一一项预算金额。{@code label} 用于拼出可定位字段的失败原因。
     *
     * @throws BizException 金额缺失、为负或超过两位小数时，错误码 {@code INVALID_AMOUNT}
     */
    public static BigDecimal requireAmount(BigDecimal amount, String label) {
        if (amount == null || amount.signum() < 0) {
            throw new BizException(ErrorCode.INVALID_AMOUNT, invalidMessage(label));
        }
        try {
            // 不四舍五入：超过两位小数视为不可表示金额，避免静默改写用户提交的值。
            return amount.setScale(AMOUNT_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new BizException(ErrorCode.INVALID_AMOUNT, invalidMessage(label));
        }
    }

    private static String invalidMessage(String label) {
        return label + "必须是保留至多两位小数的非负金额";
    }
}
