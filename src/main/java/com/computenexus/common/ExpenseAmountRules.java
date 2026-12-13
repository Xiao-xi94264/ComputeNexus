package com.computenexus.common;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 费用金额口径。费用明细的逐项金额与登记的实际费用共用同一套规则，避免两处校验漂移：
 *
 * <ul>
 *   <li>金额必须大于 0（开工前经需求方确认：登记的是实际发生的租赁费用，零元分项不是真实凭证金额）；
 *   <li>保留小数点后两位，不四舍五入，超过两位视为不可表示金额；
 *   <li>整数位不超过 10 位，与费用登记与费用明细的 {@code DECIMAL(12, 2)} 列宽一致；
 *   <li>以上情形统一 422 {@link ErrorCode#INVALID_AMOUNT}。
 * </ul>
 *
 * <p>与 {@link BudgetAmountRules} 的区别只在正负与列宽：团队与项目额度允许 0，费用不允许。
 * 币种不在本类判断：费用登记沿用算力申请的币种，由调用方取自已持久化的申请。
 */
public final class ExpenseAmountRules {

    /** 金额列 {@code DECIMAL(12, 2)} 的小数位。 */
    private static final int AMOUNT_SCALE = 2;

    /** 金额列 {@code DECIMAL(12, 2)} 的整数位数。 */
    private static final int INTEGER_DIGITS = 10;

    private ExpenseAmountRules() {
    }

    /**
     * 解析并校验一项费用金额。
     *
     * @param raw   请求中的原始金额文本
     * @param label 失败原因中定位字段的名称
     * @throws BizException 缺失、非数字、不大于 0、超过两位小数或超出列宽时返回 {@code INVALID_AMOUNT}
     */
    public static BigDecimal parsePositive(String raw, String label) {
        if (raw == null || raw.isBlank()) {
            throw invalid(label);
        }
        BigDecimal amount;
        try {
            amount = new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            throw invalid(label);
        }
        return requireRepresentable(amount, label);
    }

    /**
     * 校验并归一一个已求和的费用金额，供逐项金额与明细合计共用。
     *
     * @throws BizException 不大于 0、超过两位小数或超出列宽时返回 {@code INVALID_AMOUNT}
     */
    public static BigDecimal requireRepresentable(BigDecimal amount, String label) {
        if (amount == null || amount.signum() <= 0) {
            throw invalid(label);
        }
        BigDecimal scaled;
        try {
            scaled = amount.setScale(AMOUNT_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw invalid(label);
        }
        if (scaled.precision() - scaled.scale() > INTEGER_DIGITS) {
            throw invalid(label);
        }
        return scaled;
    }

    private static BizException invalid(String label) {
        return new BizException(ErrorCode.INVALID_AMOUNT, label + "必须是大于 0 且保留至多两位小数的金额");
    }
}
