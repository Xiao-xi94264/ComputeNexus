package com.computenexus.domain;

/** 一次筛选中已匹配的结果或带差距的备选。 */
public enum RecommendationResultStatus {

    /** 有匹配：该候选已确认满足全部已明确的必须条件与本次预算。 */
    MATCHED,

    /** 无匹配方案时供用户核对差距的备选。 */
    ALTERNATIVE
}
