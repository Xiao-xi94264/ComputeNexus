package com.computenexus.service;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 一次自动采集的结果：第三方平台接入适配器从官方来源读到的报价数据。
 *
 * <p>字段与 2-7 的统一报价登记入参对应：来源链接、真实核验时间、币种与计费明细；
 * {@code offerId} 标明结果关联的算力租赁方案。计费明细的未知项保持缺失（传 {@code null}），
 * 校验统一由登记服务执行，适配器不做本地校验。
 *
 * @param offerId          关联的算力租赁方案编号
 * @param sourceUrl        报价来源链接：第三方平台的公开计费页面
 * @param verifiedAt       真实核验时间：本次采集核对报价的时间
 * @param currency         币种
 * @param billingMode      计费方式
 * @param unitPrice        计费单价
 * @param fixedFee         固定费用，未知时为 {@code null}
 * @param billingQuantity  计费用量，未知时为 {@code null}
 * @param mandatoryFee     必收项，未知时为 {@code null}
 */
public record QuoteCollectionResult(long offerId,
                                    String sourceUrl,
                                    Instant verifiedAt,
                                    String currency,
                                    String billingMode,
                                    BigDecimal unitPrice,
                                    BigDecimal fixedFee,
                                    BigDecimal billingQuantity,
                                    BigDecimal mandatoryFee) {
}
