package com.computenexus.service;

import com.computenexus.dto.CostEstimateResponse;

import java.math.BigDecimal;

/**
 * 同币种预算判断。方案对比（05 票）与 AI 推荐（02 票）共用同一口径，避免两处漂移：
 *
 * <ul>
 *   <li>只比较同币种、预计总费用完整（即报价有效、时长、用量与计费明细齐全）的方案；</li>
 *   <li>预计总费用小于或等于预算金额为符合，超过为不符合；</li>
 *   <li>缺费、待核验、历史报价或币种不同的方案无法判断，返回 {@code null}；</li>
 *   <li>币种按规格「同币种」口径取去除首尾空白后的精确相等，不做大小写归一、不做汇率换算。</li>
 * </ul>
 *
 * <p>本类只做预算金额与币种的口径判断，不读取团队预算，也不判断方案是否满足用户的其他
 * 必须条件。调用方须把 {@code null} 视为「不进入预算内结果」，而不是「不符合」。
 */
public final class BudgetEligibility {

    private BudgetEligibility() {
    }

    /**
     * 判断一条费用估算结果是否符合本次预算。
     *
     * @param cost          费用估算结果，须为有效报价且预计总费用完整
     * @param budgetAmount  用户本次输入的预算金额
     * @param budgetCurrency 用户本次输入的预算币种
     * @return {@code true} 符合、{@code false} 超过预算；无法判断时返回 {@code null}
     */
    public static Boolean withinBudget(CostEstimateResponse cost, BigDecimal budgetAmount, String budgetCurrency) {
        if (budgetAmount == null || cost.estimatedTotalCost() == null || cost.currency() == null) {
            return null;
        }
        if (!cost.currency().trim().equals(budgetCurrency.trim())) {
            return null;
        }
        return cost.estimatedTotalCost().compareTo(budgetAmount) <= 0;
    }
}
