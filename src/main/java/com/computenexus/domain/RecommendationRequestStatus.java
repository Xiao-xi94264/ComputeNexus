package com.computenexus.domain;

/**
 * 选型需求状态。取值沿用词汇表：待补充、有匹配方案、无匹配方案。
 *
 * <p>本票只读取已保存的状态；流转规则由 02、04、06 票实现。
 */
public enum RecommendationRequestStatus {

    /** 待补充：选型需求仍缺少会影响结果的必要信息。 */
    PENDING_INPUT,

    /** 有匹配方案：至少存在一个满足用户已明确的必须满足的条件的推荐结果。 */
    MATCHED,

    /** 无匹配方案：当前数据下没有方案同时满足用户已明确的必须满足的条件。 */
    NO_MATCH
}
