package com.computenexus.domain;

/**
 * 申请变更的变动类型：识别一笔申请变更的用途（词汇表「变动类型」）。
 *
 * <p>取值按规格第 2.2 节的两类用途列出：方案变更与追加预算审批。
 * 本票只受理 {@link #SUPPLEMENTAL_BUDGET}，{@link #OFFER_CHANGE} 由 7-9 接线。
 */
public enum ApplicationChangeType {

    /** 追加预算审批：对超出原批准额度的差额申请追加额度。 */
    SUPPLEMENTAL_BUDGET,

    /** 方案变更：第三方平台、GPU 型号或卡数的变更申请（7-9）。 */
    OFFER_CHANGE
}
