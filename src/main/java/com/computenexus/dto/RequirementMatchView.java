package com.computenexus.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 一项必须满足的条件在单个方案上的匹配结果。
 *
 * <p>本票已确认口径：方案的配套配置为自由文本，无法可靠提供配套参数、单位与比较口径，
 * 因此不做数值匹配，每项结果一律 {@code UNDETERMINED}（无法判定），
 * 既不判达标也不判不达标，避免把未知当成达标或从自由文本猜测数值。
 * 请求中的要求原文在 {@code requested} 回显，供并排查看时展示。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RequirementMatchView(String condition,
                                   String requested,
                                   String result) {

    /** 匹配结果：无法判定。方案的 configuration 为自由文本，无结构化配套参数可比。 */
    public static final String RESULT_UNDETERMINED = "UNDETERMINED";
}
