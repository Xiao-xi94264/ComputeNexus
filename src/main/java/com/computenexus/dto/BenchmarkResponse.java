package com.computenexus.dto;

import com.computenexus.domain.Benchmark;

/**
 * 专业评测维护结果：新建与更新共用，返回落库后的编号、关联 GPU 型号、来源链接、
 * 测试任务、测试条件与评测结果。
 *
 * <p>只回传请求中提供的字段：GPU 型号按编号回传，型号名称等信息由其自身维护接口提供，
 * 不在此处拼接。回查以数据库为准（验收口径）。
 */
public record BenchmarkResponse(
        long benchmarkId,
        long gpuModelId,
        String sourceUrl,
        String testTask,
        String testCondition,
        String testResult) {

    public static BenchmarkResponse of(Benchmark benchmark) {
        return new BenchmarkResponse(
                benchmark.getId(),
                benchmark.getGpuModelId(),
                benchmark.getSourceUrl(),
                benchmark.getTestTask(),
                benchmark.getTestCondition(),
                benchmark.getTestResult());
    }
}
