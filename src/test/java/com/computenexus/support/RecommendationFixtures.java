package com.computenexus.support;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AI 推荐测试共用的数据夹具：清库、写入方案与参考报价。
 *
 * <p>方案、报价与入口状态直接写入 Flyway 迁移后的表，报价的核验时间按测试运行时刻派生，
 * 避免固定日期在以后某天变成历史报价。清理按外键方向进行：先清明细表，再清方案目录与账号。
 */
public final class RecommendationFixtures {

    /** 方案配套配置的自由文本，与方案卡数一起写入。 */
    public static final String TWO_GPU_CONFIG = "2 x RTX 4090 / 32 vCPU / 128GB / 1TB NVMe";

    /** 报价有效期（小时），与写入平台时的时长一致。 */
    private static final int QUOTE_VALIDITY_HOURS = 24;

    private final JdbcTemplate jdbcTemplate;

    private int sequence;

    public RecommendationFixtures(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 清空本功能涉及的全部表。共享 H2 内存库在测试类之间保留数据，必须先清明细表。
     */
    public void cleanAll() {
        // 追问记录与推荐结果都引用选型需求，必须先删。
        jdbcTemplate.update("DELETE FROM recommendation_clarification");
        jdbcTemplate.update("DELETE FROM recommendation_result");
        jdbcTemplate.update("DELETE FROM recommendation_request");
        jdbcTemplate.update("DELETE FROM reference_quote");
        jdbcTemplate.update("DELETE FROM offer");
        jdbcTemplate.update("DELETE FROM gpu_model");
        jdbcTemplate.update("DELETE FROM platform");
        jdbcTemplate.update("DELETE FROM account");
    }

    /** 有效报价的核验时间：两小时前核验，仍在有效期内。 */
    public Instant validQuote() {
        return Instant.now().minus(Duration.ofHours(2));
    }

    /** 历史报价：核验 48 小时前，到期 24 小时前，已超过报价有效期。 */
    public Instant historicalQuote() {
        return Instant.now().minus(Duration.ofHours(48));
    }

    /** 建方案时写入库内的编号、报价编号与官方租赁入口地址，供验收断言使用。 */
    public record OfferRow(long id, long quoteId, String entryUrl) {
    }

    /**
     * 写入一条方案及其报价。
     *
     * @param verifiedAt 报价核验时间；{@code null} 表示该方案尚无报价（待核验报价）
     */
    public OfferRow insertOffer(int gpuCount, String unitPrice, String fixedFee, String mandatoryFee,
                                String currency, Instant verifiedAt, String entryStatus) {
        sequence++;
        long platformId = insertPlatform("https://recommend-platform-" + sequence + ".example");
        long gpuModelId = insertGpuModel("https://recommend-vendor-" + sequence + ".example");
        String sourceUrl = "https://recommend-platform-" + sequence + ".example/offers/x";
        String entryUrl = "https://rent.example/recommend/" + sequence;

        jdbcTemplate.update("INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, "
                        + "source_url, rental_entry_url, entry_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                platformId, gpuModelId, gpuCount, TWO_GPU_CONFIG, sourceUrl, entryUrl, entryStatus);
        long offerId = jdbcTemplate.queryForObject("SELECT id FROM offer WHERE source_url = ?",
                Long.class, sourceUrl);

        // 未提供核验时间表示该方案尚无报价（待核验报价），不能进入预算内推荐。
        if (verifiedAt == null) {
            return new OfferRow(offerId, 0L, entryUrl);
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        Instant verification = verifiedAt;
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO reference_quote (offer_id, source_url, currency, billing_mode, unit_price, "
                            + "fixed_fee, billing_quantity, mandatory_fee, verified_at, expires_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, offerId);
            statement.setString(2, sourceUrl + "/quote");
            statement.setString(3, currency);
            statement.setString(4, "PER_GPU_HOUR");
            statement.setBigDecimal(5, new BigDecimal(unitPrice));
            statement.setBigDecimal(6, fixedFee == null ? null : new BigDecimal(fixedFee));
            statement.setBigDecimal(7, new BigDecimal("2.0000"));
            statement.setBigDecimal(8, mandatoryFee == null ? null : new BigDecimal(mandatoryFee));
            statement.setTimestamp(9, Timestamp.from(verification));
            statement.setTimestamp(10, Timestamp.from(verification.plus(Duration.ofHours(QUOTE_VALIDITY_HOURS))));
            return statement;
        }, keyHolder);
        long quoteId = keyHolder.getKey().longValue();
        return new OfferRow(offerId, quoteId, entryUrl);
    }

    private long insertPlatform(String sourceUrl) {
        jdbcTemplate.update("INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified) VALUES (?, ?, ?, TRUE)",
                "推荐平台", sourceUrl, QUOTE_VALIDITY_HOURS);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM platform WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }

    private long insertGpuModel(String sourceUrl) {
        jdbcTemplate.update("INSERT INTO gpu_model (name, parameters, source_url) VALUES (?, ?, ?)",
                "NVIDIA RTX 4090", "24GB GDDR6X", sourceUrl);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM gpu_model WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }
}
