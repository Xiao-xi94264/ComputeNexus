package com.computenexus.domain;

/**
 * 推荐结果行的状态。取值沿用词汇表「有匹配方案」的语义：
 * 该候选已确认满足用户已明确的必须满足的条件，并满足本次预算。
 *
 * <p>本票只写入 {@link #MATCHED}。无匹配方案时的未满足项与备选行由 05 票补充，
 * 届时在本枚举追加对应取值，不改变已保存行的含义。
 */
public enum RecommendationResultStatus {

    /** 有匹配：该候选已确认满足全部已明确的必须条件与本次预算。 */
    MATCHED
}
