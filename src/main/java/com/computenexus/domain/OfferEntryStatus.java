package com.computenexus.domain;

/**
 * 入口状态（官方租赁入口）。取值沿用词汇表：
 * 尚未确认可用、已确认可用、已确认失效。
 *
 * <p>公开查询只在 {@link #CONFIRMED_AVAILABLE} 时返回入口地址；
 * 其余两种状态只返回状态本身，不发出可跳转的地址。
 */
public enum OfferEntryStatus {

    /** 尚未确认可用：管理员尚未核对。 */
    UNCONFIRMED,

    /** 已确认可用：可公开跳转到第三方官方页面。 */
    CONFIRMED_AVAILABLE,

    /** 已确认失效：关闭跳转，保留入口状态供查看。 */
    CONFIRMED_INVALID
}
