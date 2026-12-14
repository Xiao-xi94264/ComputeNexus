package com.computenexus.dto;

/**
 * 第三方平台登记请求体：名称、来源链接，以及可选的报价有效期（小时）。
 *
 * <p>{@code quoteValidityHours} 省略或为 {@code null} 时按默认 24 小时生效；
 * 具体校验在服务层完成，本类只承载入参。
 */
public class PlatformRegistrationRequest {

    private String name;

    private String sourceUrl;

    private Integer quoteValidityHours;

    /** 管理员已核验平台面向中国大陆提供服务且以人民币计价。 */
    private Boolean mainlandChinaVerified;

    public Boolean getMainlandChinaVerified() {
        return mainlandChinaVerified;
    }

    public void setMainlandChinaVerified(Boolean mainlandChinaVerified) {
        this.mainlandChinaVerified = mainlandChinaVerified;
    }

    public PlatformRegistrationRequest() {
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

    public Integer getQuoteValidityHours() {
        return quoteValidityHours;
    }

    public void setQuoteValidityHours(Integer quoteValidityHours) {
        this.quoteValidityHours = quoteValidityHours;
    }
}
