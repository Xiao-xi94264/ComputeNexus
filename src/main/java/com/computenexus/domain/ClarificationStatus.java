package com.computenexus.domain;

/**
 * 追问记录状态。取值沿用词汇表：待回答、已回答。
 *
 * <p>只有「待回答」的追问接受回答；保存一次有效回答后即为「已回答」，
 * 因此一个追问编号至多保存一次有效回答。
 */
public enum ClarificationStatus {

    /** 待回答：追问已保存，仍待本人提交有效回答。 */
    AWAITING_ANSWER,

    /** 已回答：已保存本人提交的有效回答。 */
    ANSWERED
}
