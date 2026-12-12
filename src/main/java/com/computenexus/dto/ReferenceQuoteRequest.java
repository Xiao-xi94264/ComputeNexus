package com.computenexus.dto;

import java.math.BigDecimal;

/**
 * 管理员登记通过核验的参考报价的请求体：来源链接、真实核验时间、币种与计费明细。
 *
 * <p>核验时间以字符串接收，由服务层解析 ISO-8601 绝对时刻，使格式问题返回统一的
 * {@code INVALID_QUOTE} 返回体，而不是容器默认的错误页；报价有效期不由请求给出，
 * 按规格第 5 节取登记时适用的平台报价有效期。库列按微秒精度保存，超过微秒的小数位在登记时截断。
 *
 * <p>计费明细按规格第 3 节拆成计费方式、计费单价、固定费用、计费用量与必收项；
 * 后三项可以缺失，缺失即保留未知，不与 0 等价。
 */
public class ReferenceQuoteRequest {

    private String sourceUrl;

    private String verifiedAt;

    private String currency;

    private String billingMode;

    private BigDecimal unitPrice;

    private BigDecimal fixedFee;

    private BigDecimal billingQuantity;

    private BigDecimal mandatoryFee;

    public String getSourceUrl() {
        return sourceUrl;
    }

    public void setSourceUrl(String sourceUrl) {
        this.sourceUrl = sourceUrl;
    }

    public String getVerifiedAt() {
        return verifiedAt;
    }

    public void setVerifiedAt(String verifiedAt) {
        this.verifiedAt = verifiedAt;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public String getBillingMode() {
        return billingMode;
    }

    public void setBillingMode(String billingMode) {
        this.billingMode = billingMode;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public void setUnitPrice(BigDecimal unitPrice) {
        this.unitPrice = unitPrice;
    }

    public BigDecimal getFixedFee() {
        return fixedFee;
    }

    public void setFixedFee(BigDecimal fixedFee) {
        this.fixedFee = fixedFee;
    }

    public BigDecimal getBillingQuantity() {
        return billingQuantity;
    }

    public void setBillingQuantity(BigDecimal billingQuantity) {
        this.billingQuantity = billingQuantity;
    }

    public BigDecimal getMandatoryFee() {
        return mandatoryFee;
    }

    public void setMandatoryFee(BigDecimal mandatoryFee) {
        this.mandatoryFee = mandatoryFee;
    }
}
