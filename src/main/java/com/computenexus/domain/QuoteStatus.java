package com.computenexus.domain;

/**
 * 报价在本次读取时的展示状态。取值沿用词汇表：
 * 待核验报价、有效报价、历史报价。
 *
 * <p>报价是否有效不落库，读取时按核验时间、到期时间和当前时间判定：
 * 尚无成功核验的报价为 {@link #PENDING_VERIFICATION}；
 * 当前时间早于到期时间为 {@link #VALID}（有效报价）；
 * 当前时间达到到期时间即 {@link #HISTORICAL}（历史报价）。
 */
public enum QuoteStatus {

    /** 待核验报价：尚无成功核验结果，不展示价格。 */
    PENDING_VERIFICATION,

    /** 有效报价：已成功核验且未到到期时间。 */
    VALID,

    /** 历史报价：已到到期时间，保留金额、来源链接与核验时间供查看。 */
    HISTORICAL
}
