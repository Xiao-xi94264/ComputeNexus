package com.computenexus.domain;

import org.springframework.data.annotation.Id;

/**
 * 第三方平台（Spring Data JDBC 实体）：提供实际 GPU 算力租赁与付款入口的外部服务方。
 *
 * <p>平台只保存名称、来源链接和该平台后续登记报价所用的报价有效期，不保存任何内部预算或订单信息。
 * 来源链接唯一，既是管理员核对的原始页面，也是判定重复登记的依据。
 */
public class Platform {

    @Id
    private Long id;

    private String name;

    /** 来源链接：用于核对平台数据的原始公开页面地址。 */
    private String sourceUrl;

    /** 报价有效期（小时）：该平台随后登记的报价按此值计算到期时间。 */
    private int quoteValidityHours;

    private boolean mainlandChinaVerified;

    public boolean isMainlandChinaVerified() {
        return mainlandChinaVerified;
    }

    public void setMainlandChinaVerified(boolean mainlandChinaVerified) {
        this.mainlandChinaVerified = mainlandChinaVerified;
    }

    public Platform() {
    }

    public Platform(String name, String sourceUrl, int quoteValidityHours) {
        this.name = name;
        this.sourceUrl = sourceUrl;
        this.quoteValidityHours = quoteValidityHours;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public void setSourceUrl(String sourceUrl) {
        this.sourceUrl = sourceUrl;
    }

    public int getQuoteValidityHours() {
        return quoteValidityHours;
    }

    public void setQuoteValidityHours(int quoteValidityHours) {
        this.quoteValidityHours = quoteValidityHours;
    }
}
