package com.computenexus.dto;

/**
 * 更新第三方平台报价有效期的请求体。
 *
 * <p>与登记接口不同，这里的报价有效期是必填入参（规格第 4 节：入参为「第三方平台编号、报价有效期」，
 * 未像登记那样标注「可选」）：缺失或非正整数都按 {@code INVALID_INPUT} 拒绝，不回落默认值。
 */
public record QuoteWindowUpdateRequest(Integer quoteValidityHours) {
}
