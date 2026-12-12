package com.computenexus.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * 参考报价：一次成功核验得到的第三方平台租赁价格及其时效。
 *
 * <p>核验时间与到期时间在登记时保存；读取时不再重算，只按当前时间判定展示状态。
 */
public class ReferenceQuote {

    private Long id;

    private Long offerId;

    private String sourceUrl;

    private String currency;

    /** 计费方式，例如按卡每小时。 */
    private String billingMode;

    /** 计费单价。 */
    private BigDecimal unitPrice;

    /** 固定费用。 */
    private BigDecimal fixedFee;

    /** 计费用量。 */
    private BigDecimal billingQuantity;

    /** 必收项。 */
    private BigDecimal mandatoryFee;

    /** 核验时间：报价有效期从该时间起算。 */
    private Instant verifiedAt;

    /** 到期时间：核验时间加适用的报价有效期。 */
    private Instant expiresAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getOfferId() {
        return offerId;
    }

    public void setOfferId(Long offerId) {
        this.offerId = offerId;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public void setSourceUrl(String sourceUrl) {
        this.sourceUrl = sourceUrl;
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

    public Instant getVerifiedAt() {
        return verifiedAt;
    }

    public void setVerifiedAt(Instant verifiedAt) {
        this.verifiedAt = verifiedAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    /**
     * 判断两条报价是否为「同一内容」：来源链接、币种、计费方式与计费明细逐项相同。
     *
     * <p>金额按数值比较（{@code 9.9} 与 {@code 9.90} 视为同一单价），未知项只与未知项相等，
     * 不与 0 等价；核验时间不参与比较，由调用方单独判定先后或相同。
     *
     * @param other 另一条报价，允许为空；为空时视为内容不同
     */
    public boolean hasSameContentAs(ReferenceQuote other) {
        return other != null
                && Objects.equals(sourceUrl, other.sourceUrl)
                && Objects.equals(currency, other.currency)
                && Objects.equals(billingMode, other.billingMode)
                && sameAmount(unitPrice, other.unitPrice)
                && sameAmount(fixedFee, other.fixedFee)
                && sameAmount(billingQuantity, other.billingQuantity)
                && sameAmount(mandatoryFee, other.mandatoryFee);
    }

    private static boolean sameAmount(BigDecimal left, BigDecimal right) {
        if (left == null || right == null) {
            return left == right;
        }
        return left.compareTo(right) == 0;
    }
}
