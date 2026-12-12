package com.computenexus.service;

import com.computenexus.domain.ReferenceQuote;

/**
 * 参考报价登记的结果，供控制层区分新建与重复登记：
 * {@code created = true} 表示本次写入了新报价并返回 201，{@code false} 表示原样重复登记、
 * 返回已有的那条报价并回应 200（规格第 3、4 节）。
 *
 * @param quote   本次登记的报价；重复登记时为库内既有报价，核验时间与到期时间保持原值
 * @param created 本次是否新建了报价
 */
public record QuoteRegistrationResult(ReferenceQuote quote, boolean created) {
}
