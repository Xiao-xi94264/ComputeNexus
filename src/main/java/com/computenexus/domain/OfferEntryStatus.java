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
    CONFIRMED_INVALID;

    /**
     * 管理员核对后能否从当前状态到达目标状态（规格 2.3 前两行）。
     *
     * <p>允许的流转只有：尚未确认可用 → 已确认可用、尚未确认可用 → 已确认失效、
     * 已确认失效 → 已确认可用、已确认可用 → 已确认失效。目标与当前相同不算流转
     * （2.4 节：未列为允许的状态流转一律拒绝）；尚未确认可用只能由地址变更回落产生，
     * 不能由管理员直接请求。
     *
     * @param target 本次请求的入口状态
     * @return 该流转是否在规格允许的列表内
     */
    public boolean canTransitionTo(OfferEntryStatus target) {
        return switch (this) {
            case UNCONFIRMED -> target == CONFIRMED_AVAILABLE || target == CONFIRMED_INVALID;
            case CONFIRMED_AVAILABLE -> target == CONFIRMED_INVALID;
            case CONFIRMED_INVALID -> target == CONFIRMED_AVAILABLE;
        };
    }
}
