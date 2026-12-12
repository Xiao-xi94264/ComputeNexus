package com.computenexus.mapper;

import com.computenexus.domain.OfferConfiguration;
import com.computenexus.domain.OfferEntryStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 算力租赁方案配置的写入与回读仓储。
 *
 * <p>写入使用显式 SQL 而非派生仓储：V6 在 {@code (platform_id, source_url, gpu_model_id, gpu_count,
 * configuration)} 上建了唯一约束，显式 SQL 经 {@link NamedParameterJdbcTemplate} 执行时，
 * 唯一冲突会被翻译为 {@code DuplicateKeyException}，服务层据此返回 {@code DUPLICATE_RECORD}；
 * Spring Data JDBC 的派生 {@code save} 只会把它包成 {@code DbActionExecutionException}。
 *
 * <p>更新前的当前记录（入口状态与入口地址）由 {@link #findById(long)} 读取，
 * 供服务层判断地址是否变更以及状态是否回落，公开查询仍走 {@link OfferRepository}。
 */
@Component
public class OfferConfigurationRepository {

    private static final String INSERT_OFFER = """
            INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration,
                               source_url, rental_entry_url, entry_status)
            VALUES (:platformId, :gpuModelId, :gpuCount, :configuration,
                    :sourceUrl, :rentalEntryUrl, :entryStatus)
            """;

    private static final String UPDATE_OFFER = """
            UPDATE offer
            SET platform_id = :platformId, gpu_model_id = :gpuModelId, gpu_count = :gpuCount,
                configuration = :configuration, source_url = :sourceUrl,
                rental_entry_url = :rentalEntryUrl, entry_status = :entryStatus
            WHERE id = :id
            """;

    private static final String SELECT_OFFER = """
            SELECT id, platform_id, gpu_model_id, gpu_count, configuration,
                   source_url, rental_entry_url, entry_status
            FROM offer
            WHERE id = :id
            """;

    /**
     * 入口维护只改入口状态与入口地址两列：平台、型号、卡数、配套配置、来源链接与所有报价记录
     * 都不在语句里，入口核对因此不可能改动方案配置或报价时效（13 票验收）。
     */
    private static final String UPDATE_ENTRY = """
            UPDATE offer
            SET rental_entry_url = :rentalEntryUrl, entry_status = :entryStatus
            WHERE id = :id
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public OfferConfigurationRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 写入一条新方案并返回自增编号。
     *
     * @throws org.springframework.dao.DuplicateKeyException 同一平台下来源、型号、卡数与配置的组合已存在
     */
    public long insert(OfferConfiguration offer) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(INSERT_OFFER, paramsOf(offer), keyHolder, new String[]{"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "新建算力租赁方案应返回自增编号").longValue();
    }

    /**
     * 按编号原位覆盖方案配置与入口状态。
     *
     * @return 受影响的记录数：编号不存在时为 0
     * @throws org.springframework.dao.DuplicateKeyException 组合与其他方案冲突
     */
    public int update(long id, OfferConfiguration offer) {
        MapSqlParameterSource params = paramsOf(offer);
        params.addValue("id", id);
        return jdbcTemplate.update(UPDATE_OFFER, params);
    }

    /**
     * 入口维护：只写入口地址与入口状态两列。
     *
     * @return 受影响的记录数：编号不存在时为 0
     */
    public int updateEntry(long id, String rentalEntryUrl, OfferEntryStatus entryStatus) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("id", id);
        params.addValue("rentalEntryUrl", rentalEntryUrl);
        params.addValue("entryStatus", entryStatus.name());
        return jdbcTemplate.update(UPDATE_ENTRY, params);
    }

    /**
     * 按编号读取方案配置；编号不存在时返回空。
     */
    public Optional<OfferConfiguration> findById(long id) {
        List<OfferConfiguration> offers = jdbcTemplate.query(SELECT_OFFER,
                new MapSqlParameterSource("id", id), (rs, rowNum) -> {
                    OfferConfiguration offer = new OfferConfiguration();
                    offer.setId(rs.getLong("id"));
                    offer.setPlatformId(rs.getLong("platform_id"));
                    offer.setGpuModelId(rs.getLong("gpu_model_id"));
                    offer.setGpuCount(rs.getInt("gpu_count"));
                    offer.setConfiguration(rs.getString("configuration"));
                    offer.setSourceUrl(rs.getString("source_url"));
                    offer.setRentalEntryUrl(rs.getString("rental_entry_url"));
                    offer.setEntryStatus(OfferEntryStatus.valueOf(rs.getString("entry_status")));
                    return offer;
                });
        return offers.stream().findFirst();
    }

    private MapSqlParameterSource paramsOf(OfferConfiguration offer) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("platformId", offer.getPlatformId());
        params.addValue("gpuModelId", offer.getGpuModelId());
        params.addValue("gpuCount", offer.getGpuCount());
        params.addValue("configuration", offer.getConfiguration());
        params.addValue("sourceUrl", offer.getSourceUrl());
        params.addValue("rentalEntryUrl", offer.getRentalEntryUrl());
        params.addValue("entryStatus", offer.getEntryStatus().name());
        return params;
    }
}
