package com.computenexus.domain;

/**
 * 追问类型：区分一条追问所指的选型关键信息，并决定回答内容的校验口径。
 *
 * <p>声明顺序即追问顺序：缺租用时长时先问时长，再问预算（规格第 2 节与 ADR 0013
 * 「先确认时长再判断总费用或预算」）。追问内容随类型定义，避免追问文案在两处分别维护。
 */
public enum ClarificationKind {

    /** 租用时长：缺少时无法计算预计总费用，回答为小时数。 */
    RENTAL_DURATION("请补充预计租用时长（小时），用于计算预计总费用并判断是否在预算内。"),

    /** 预算：缺少时无法判断预算符合，回答为金额与币种。 */
    BUDGET("请补充预算金额与币种，用于判断方案是否在本次预算内。");

    private final String questionContent;

    ClarificationKind(String questionContent) {
        this.questionContent = questionContent;
    }

    /** 该类型追问的追问内容。 */
    public String getQuestionContent() {
        return questionContent;
    }
}
