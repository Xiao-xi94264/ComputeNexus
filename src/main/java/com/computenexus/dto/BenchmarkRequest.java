package com.computenexus.dto;

/**
 * 专业评测维护请求体：GPU 型号、来源链接、测试任务、测试条件与评测结果。
 *
 * <p>字段一律按字符串接收，由服务层统一校验并映射为规格第 4 节的错误码，
 * 使空值、越界、编号非法与来源不合规都返回统一返回体，而不是容器默认的错误页。
 * GPU 型号按编号引用已有记录，缺省或不合法按 {@code INVALID_INPUT} 拒绝，
 * 编号合法但记录不存在才按 {@code GPU_MODEL_NOT_FOUND} 拒绝。
 */
public class BenchmarkRequest {

    private String gpuModelId;

    private String sourceUrl;

    private String testTask;

    private String testCondition;

    private String testResult;

    public String getGpuModelId() {
        return gpuModelId;
    }

    public void setGpuModelId(String gpuModelId) {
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
