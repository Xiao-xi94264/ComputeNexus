package com.computenexus.mapper;

import com.computenexus.domain.Benchmark;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * 专业评测写入仓储。
 *
 * <p>写入使用显式 SQL 而非派生仓储：V10 在「来源链接 + GPU 型号 + 测试任务 + 测试条件」上建了
 * 唯一约束，显式 SQL 经 {@link NamedParameterJdbcTemplate} 执行时，唯一冲突会被翻译为
 * {@code DuplicateKeyException}，服务层据此返回 {@code DUPLICATE_RECORD}；
 * Spring Data JDBC 的派生 {@code save} 只会把它包成 {@code DbActionExecutionException}。
 *
 * <p>判重不采用「先查后写」：并发提交同一组合时，先查后写仍会让两条请求同时通过检查，
 * 交给唯一约束判定才能保证同一组合只落一条记录。
 */
@Component
public class BenchmarkRepository {

    private static final String INSERT_BENCHMARK = """
            INSERT INTO benchmark (gpu_model_id, source_url, test_task, test_condition, test_result)
            VALUES (:gpuModelId, :sourceUrl, :testTask, :testCondition, :testResult)
            """;

    private static final String UPDATE_BENCHMARK = """
            UPDATE benchmark
            SET gpu_model_id = :gpuModelId,
                source_url = :sourceUrl,
                test_task = :testTask,
                test_condition = :testCondition,
                test_result = :testResult
            WHERE id = :id
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public BenchmarkRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 写入一条新记录并返回自增编号。
     *
     * @throws org.springframework.dao.DuplicateKeyException 唯一组合已被其他记录占用
     */
    public long insert(Benchmark benchmark) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(INSERT_BENCHMARK, paramsOf(benchmark), keyHolder, new String[]{"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "新建专业评测应返回自增编号").longValue();
    }

    /**
     * 按编号原位覆盖 GPU 型号、来源链接、测试任务、测试条件与评测结果。
     *
     * @return 受影响的记录数：编号不存在时为 0
     * @throws org.springframework.dao.DuplicateKeyException 唯一组合已被其他记录占用
     */
    public int update(long id, Benchmark benchmark) {
        MapSqlParameterSource params = paramsOf(benchmark);
        params.addValue("id", id);
        return jdbcTemplate.update(UPDATE_BENCHMARK, params);
    }

    private MapSqlParameterSource paramsOf(Benchmark benchmark) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("gpuModelId", benchmark.getGpuModelId());
        params.addValue("sourceUrl", benchmark.getSourceUrl());
        params.addValue("testTask", benchmark.getTestTask());
        params.addValue("testCondition", benchmark.getTestCondition());
        params.addValue("testResult", benchmark.getTestResult());
        return params;
    }
}
