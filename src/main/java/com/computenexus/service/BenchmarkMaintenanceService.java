package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.SourceLinkValidator;
import com.computenexus.domain.Benchmark;
import com.computenexus.dto.BenchmarkRequest;
import com.computenexus.mapper.BenchmarkRepository;
import com.computenexus.mapper.GpuModelRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 专业评测维护：管理员逐条登记或更新可追溯来源的评测，并关联已有 GPU 型号。
 *
 * <p>校验顺序固定：编号格式 → 请求体字段 → 引用的 GPU 型号存在性 → 写入。
 * 因此入参问题先于数据库访问报出；更新在写入前完成全部校验，校验失败时不会触碰原记录。
 *
 * <p>唯一组合「来源链接 + GPU 型号 + 测试任务 + 测试条件」由 V10 的唯一约束判定，
 * 撞约束时转成 {@code DUPLICATE_RECORD}；不在应用内先查后写，避免并发下漏判。
 * 来源判定沿用 {@link SourceLinkValidator} 的结构校验口径，不判断域名归属。
 */
@Service
public class BenchmarkMaintenanceService {

    /** 与 V10 迁移 {@code benchmark.test_task VARCHAR(255)} 一致。 */
    private static final int TEST_TASK_MAX_LENGTH = 255;

    /** 与 V10 迁移 {@code benchmark.test_condition VARCHAR(1024)} 一致。 */
    private static final int TEST_CONDITION_MAX_LENGTH = 1024;

    /** 与 V10 迁移 {@code benchmark.test_result VARCHAR(2048)} 一致。 */
    private static final int TEST_RESULT_MAX_LENGTH = 2048;

    private static final String BENCHMARK_ID_MESSAGE = "专业评测编号必须是正整数";

    private static final String GPU_MODEL_ID_MESSAGE = "GPU 型号编号必须是正整数";

    private static final String GPU_MODEL_NOT_FOUND_MESSAGE = "GPU 型号不存在";

    private static final String BENCHMARK_NOT_FOUND_MESSAGE = "专业评测不存在";

    private final BenchmarkRepository benchmarkRepository;

    private final GpuModelRepository gpuModelRepository;

    public BenchmarkMaintenanceService(BenchmarkRepository benchmarkRepository,
                                       GpuModelRepository gpuModelRepository) {
        this.benchmarkRepository = benchmarkRepository;
        this.gpuModelRepository = gpuModelRepository;
    }

    /**
     * 新建专业评测，关联已有 GPU 型号。
     *
     * @throws BizException 编号或文本字段不合法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      来源不合规返回 {@link ErrorCode#INVALID_SOURCE}；
     *                      引用的 GPU 型号不存在返回 {@link ErrorCode#GPU_MODEL_NOT_FOUND}；
     *                      唯一组合已存在返回 {@link ErrorCode#DUPLICATE_RECORD}
     */
    public Benchmark create(BenchmarkRequest request) {
        Benchmark benchmark = validated(request);
        requireExistingGpuModel(benchmark.getGpuModelId());
        try {
            benchmark.setId(benchmarkRepository.insert(benchmark));
        } catch (DuplicateKeyException e) {
            throw duplicateRecord();
        }
        return benchmark;
    }

    /**
     * 按编号更新专业评测，原位覆盖 GPU 型号、来源链接、测试任务、测试条件与评测结果。
     *
     * @throws BizException 编号或文本字段不合法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      来源不合规返回 {@link ErrorCode#INVALID_SOURCE}；
     *                      引用的 GPU 型号不存在返回 {@link ErrorCode#GPU_MODEL_NOT_FOUND}；
     *                      评测编号不存在返回 {@link ErrorCode#BENCHMARK_NOT_FOUND}；
     *                      唯一组合已被其他评测占用返回 {@link ErrorCode#DUPLICATE_RECORD}
     */
    public Benchmark update(String benchmarkId, BenchmarkRequest request) {
        long id = parseId(benchmarkId, BENCHMARK_ID_MESSAGE);
        // 校验在写入前完成：来源不合规、入参越界或型号不存在时，原记录不会被更新语句碰到。
        Benchmark values = validated(request);
        values.setId(id);
        requireExistingGpuModel(values.getGpuModelId());
        int updatedRows;
        try {
            updatedRows = benchmarkRepository.update(id, values);
        } catch (DuplicateKeyException e) {
            throw duplicateRecord();
        }
        if (updatedRows == 0) {
            throw new BizException(ErrorCode.BENCHMARK_NOT_FOUND, BENCHMARK_NOT_FOUND_MESSAGE);
        }
        return values;
    }

    private Benchmark validated(BenchmarkRequest request) {
        if (request == null) {
            throw invalidInput("请求体不能为空");
        }
        Benchmark benchmark = new Benchmark();
        benchmark.setGpuModelId(parseId(request.getGpuModelId(), GPU_MODEL_ID_MESSAGE));
        benchmark.setTestTask(requireText(request.getTestTask(), "测试任务", TEST_TASK_MAX_LENGTH));
        benchmark.setTestCondition(
                requireText(request.getTestCondition(), "测试条件", TEST_CONDITION_MAX_LENGTH));
        benchmark.setTestResult(requireText(request.getTestResult(), "评测结果", TEST_RESULT_MAX_LENGTH));
        benchmark.setSourceUrl(SourceLinkValidator.requirePublicPageUrl(request.getSourceUrl()));
        return benchmark;
    }

    private void requireExistingGpuModel(long gpuModelId) {
        gpuModelRepository.findById(gpuModelId)
                .orElseThrow(() -> new BizException(
                        ErrorCode.GPU_MODEL_NOT_FOUND, GPU_MODEL_NOT_FOUND_MESSAGE));
    }

    private String requireText(String raw, String field, int maxLength) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(field + "不能为空");
        }
        String value = raw.trim();
        if (value.length() > maxLength) {
            throw invalidInput(field + "长度不能超过 " + maxLength + " 字符");
        }
        return value;
    }

    private long parseId(String raw, String message) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(message);
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(message);
        }
        if (value < 1) {
            throw invalidInput(message);
        }
        return value;
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }

    private BizException duplicateRecord() {
        return new BizException(ErrorCode.DUPLICATE_RECORD, "该来源、GPU 型号、测试任务与测试条件的组合已有评测记录");
    }
}
