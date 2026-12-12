package com.computenexus.domain;

import org.springframework.data.annotation.Id;

/**
 * 专业评测：可追溯来源的 GPU 性能评测记录，包含测试任务、测试条件与评测结果。
 *
 * <p>评测结果与 GPU 参数是不同来源的数据（ADR 0009）：专业评测必须关联已有 GPU 型号，
 * 并保留测试所用的任务与条件，否则同一型号的成绩无法比较。
 * 表结构见 V10 的 {@code benchmark}；唯一组合由数据库约束保证，不由本类判定。
 */
public class Benchmark {

    @Id
    private Long id;

    /** 关联的 GPU 型号编号，必须指向已有的 {@code gpu_model} 记录。 */
    private Long gpuModelId;

    /** 来源链接：评测发布页的原始公开地址。 */
    private String sourceUrl;

    /** 测试任务：评测中运行的工作内容。 */
    private String testTask;

    /** 测试条件：评测采用的硬件、配置或环境条件。 */
    private String testCondition;

    /** 评测结果：在指定测试任务和测试条件下得到的指标记录。 */
    private String testResult;

    public Benchmark() {
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getGpuModelId() {
        return gpuModelId;
    }

    public void setGpuModelId(Long gpuModelId) {
        this.gpuModelId = gpuModelId;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public void setSourceUrl(String sourceUrl) {
        this.sourceUrl = sourceUrl;
    }

    public String getTestTask() {
        return testTask;
    }

    public void setTestTask(String testTask) {
        this.testTask = testTask;
    }

    public String getTestCondition() {
        return testCondition;
    }

    public void setTestCondition(String testCondition) {
        this.testCondition = testCondition;
    }

    public String getTestResult() {
        return testResult;
    }

    public void setTestResult(String testResult) {
        this.testResult = testResult;
    }
}
