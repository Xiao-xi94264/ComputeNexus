package com.computenexus.mapper;

import com.computenexus.domain.CollectionRun;
import com.computenexus.domain.CollectionRunStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;

/**
 * 采集记录的写入与分页读取仓储。
 *
 * <p>写入使用显式 SQL 经 {@link NamedParameterJdbcTemplate} 执行，与既有仓储一致；
 * 读取联查 {@code platform} 表填充平台名称，供管理员核对采集来源。
 */
@Component
public class CollectionRunRepository {

    private static final String INSERT_RUN = """
            INSERT INTO collection_run (platform_id, recorded_at, status, reason, offer_id)
            VALUES (:platformId, :recordedAt, :status, :reason, :offerId)
            """;

    private static final String SELECT_RUNS = """
            SELECT cr.id, cr.platform_id, p.name AS platform_name, cr.recorded_at, cr.status, cr.reason, cr.offer_id
            FROM collection_run cr
            JOIN platform p ON p.id = cr.platform_id
            """;

    private static final String PLATFORM_FILTER = " WHERE p.name = :platformName";

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public CollectionRunRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 写入一条采集记录并返回自增编号。
     */
    public long insert(CollectionRun run) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("platformId", run.getPlatformId());
        params.addValue("recordedAt", Timestamp.from(run.getRecordedAt()));
        params.addValue("status", run.getStatus().name());
        params.addValue("reason", run.getReason());
        params.addValue("offerId", run.getOfferId());
        jdbcTemplate.update(INSERT_RUN, params, keyHolder, new String[]{"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "保存采集记录应返回自增编号").longValue();
    }

    /**
     * 统计采集记录总数；{@code platformName} 非空时只统计该第三方平台的记录。
     */
    public long count(String platformName) {
        StringBuilder sql = new StringBuilder(
                "SELECT COUNT(*) FROM collection_run cr JOIN platform p ON p.id = cr.platform_id");
        MapSqlParameterSource params = new MapSqlParameterSource();
        if (platformName != null) {
            sql.append(PLATFORM_FILTER);
            params.addValue("platformName", platformName);
        }
        Long count = jdbcTemplate.queryForObject(sql.toString(), params, Long.class);
        return count == null ? 0L : count;
    }

    /**
     * 按记录时间倒序读取一页采集记录；{@code platformName} 非空时只返回该第三方平台的记录。
     *
     * <p>同一记录时间再按编号倒序，结果稳定可复现。
     */
    public List<CollectionRun> findPage(String platformName, int limit, long offset) {
        StringBuilder sql = new StringBuilder(SELECT_RUNS);
        MapSqlParameterSource params = new MapSqlParameterSource();
        if (platformName != null) {
            sql.append(PLATFORM_FILTER);
            params.addValue("platformName", platformName);
        }
        sql.append(" ORDER BY cr.recorded_at DESC, cr.id DESC LIMIT :limit OFFSET :offset");
        params.addValue("limit", limit);
        params.addValue("offset", offset);
        return jdbcTemplate.query(sql.toString(), params, this::mapRun);
    }

    private CollectionRun mapRun(ResultSet rs, int rowNum) throws SQLException {
        CollectionRun run = new CollectionRun();
        run.setId(rs.getLong("id"));
        run.setPlatformId(rs.getLong("platform_id"));
        run.setPlatformName(rs.getString("platform_name"));
        run.setRecordedAt(rs.getTimestamp("recorded_at").toInstant());
        run.setStatus(CollectionRunStatus.valueOf(rs.getString("status")));
        run.setReason(rs.getString("reason"));
        long offerId = rs.getLong("offer_id");
        run.setOfferId(rs.wasNull() ? null : offerId);
        return run;
    }
}
