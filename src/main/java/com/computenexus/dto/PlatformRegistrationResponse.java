package com.computenexus.dto;

/**
 * 第三方平台登记结果：平台编号与本次实际生效的报价有效期。
 *
 * <p>{@code quoteValidityHours} 是落库后的生效值，未指定时为默认的 24 小时；
 * 同时回显名称与来源链接，便于调用方核对本次登记的内容。
 */
public record PlatformRegistrationResponse(long platformId,
                                           String name,
                                           String sourceUrl,
                                           int quoteValidityHours, boolean mainlandChinaVerified) {
}
