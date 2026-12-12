package com.computenexus.domain;

import org.springframework.data.annotation.Id;

/**
 * GPU 型号：厂商公开规格的最小记录，供后续算力租赁方案与专业评测引用。
 *
 * <p>型号名称、GPU 参数与来源链接由管理员逐条维护，来源需为厂商官网或官方规格页面（ADR 0009）。
 * 表结构沿用 V6 的 {@code gpu_model}，本票不新增迁移。
 */
public class GpuModel {

    @Id
    private Long id;

    private String name;

    /** GPU 参数：厂商公开规格的文本描述。 */
    private String parameters;

    /** 来源链接：核对参数所用的原始公开页面地址。 */
    private String sourceUrl;

    public GpuModel() {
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
