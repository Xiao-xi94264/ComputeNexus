package com.computenexus.mapper;

import com.computenexus.domain.GpuModel;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * GPU 型号写入仓储。
 *
 * <p>写入使用显式 SQL 而非派生仓储：V6 在 {@code source_url} 上建了唯一约束，显式 SQL 经
 * {@link NamedParameterJdbcTemplate} 执行时，唯一冲突会被翻译为
 * {@code DuplicateKeyException}，服务层据此返回 {@code DUPLICATE_RECORD}；
 * Spring Data JDBC 的派生 {@code save} 只会把它包成 {@code DbActionExecutionException}。
 *
 * <p>本类同时提供按编号读取：专业评测（5 票）与算力租赁方案（6 票）都要先确认引用的型号已存在，
 * 读取只回传落库字段，不参与写入路径的判重。
 */
@Component
public class GpuModelRepository {

    private static final String SELECT_GPU_MODEL_BY_ID = """
            SELECT id, name, parameters, source_url
            FROM gpu_model
            WHERE id = :id
            """;

    private static final String INSERT_GPU_MODEL = """
            INSERT INTO gpu_model (name, parameters, source_url)
            VALUES (:name, :parameters, :sourceUrl)
            """;

    private static final String UPDATE_GPU_MODEL = """
            UPDATE gpu_model
            SET name = :name, parameters = :parameters, source_url = :sourceUrl
            WHERE id = :id
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public GpuModelRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 写入一条新记录并返回自增编号。
     *
     * @throws org.springframework.dao.DuplicateKeyException 来源链接已被其他记录占用
     */
    public long insert(GpuModel model) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(INSERT_GPU_MODEL, paramsOf(model), keyHolder, new String[]{"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "新建 GPU 型号应返回自增编号").longValue();
    }

    /**
     * 按编号原位覆盖名称、参数与来源链接。
     *
     * @return 受影响的记录数：编号不存在时为 0
     * @throws org.springframework.dao.DuplicateKeyException 来源链接已被其他记录占用
     */
    public int update(long id, GpuModel model) {
        MapSqlParameterSource params = paramsOf(model);
        params.addValue("id", id);
        return jdbcTemplate.update(UPDATE_GPU_MODEL, params);
    }

    /**
     * 按编号读取 GPU 型号，供引用型号的入口确认其已存在。
     *
     * @return 存在时返回落库的型号，编号不存在时为空
     */
    public Optional<GpuModel> findById(long id) {
        List<GpuModel> found = jdbcTemplate.query(SELECT_GPU_MODEL_BY_ID,
                new MapSqlParameterSource("id", id),
                (rs, rowNum) -> {
                    GpuModel model = new GpuModel();
                    model.setId(rs.getLong("id"));
                    model.setName(rs.getString("name"));
                    model.setParameters(rs.getString("parameters"));
                    model.setSourceUrl(rs.getString("source_url"));
                    return model;
                });
        return found.stream().findFirst();
    }

    private MapSqlParameterSource paramsOf(GpuModel model) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("name", model.getName());
        params.addValue("parameters", model.getParameters());
        params.addValue("sourceUrl", model.getSourceUrl());
        return params;
    }
}
