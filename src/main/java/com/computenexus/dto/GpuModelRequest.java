package com.computenexus.dto;

/**
 * GPU 型号维护请求体：型号名称、GPU 参数与来源链接。
 *
 * <p>字段一律按字符串接收，由服务层统一校验并映射为规格第 4 节的错误码，
 * 使空值、越界与来源不合规都返回统一返回体，而不是容器默认的错误页。
 */
public class GpuModelRequest {

    private String name;

    private String parameters;

    private String sourceUrl;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getParameters() {
        return parameters;
    }

    public void setParameters(String parameters) {
        this.parameters = parameters;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public void setSourceUrl(String sourceUrl) {
        this.sourceUrl = sourceUrl;
    }
}
