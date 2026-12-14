package com.computenexus.mapper;

import com.computenexus.domain.ReferenceQuote;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 参考报价的读写仓储。
 *
 * <p>写入使用显式 SQL 而非派生仓储：V6 在 {@code (offer_id, verified_at)} 上建了唯一约束，
 * 显式 SQL 经 {@link NamedParameterJdbcTemplate} 执行时，唯一冲突会被翻译为
 * {@code DuplicateKeyException}，服务层据此区分「并发下的重复登记」与「内容冲突」；
 * Spring Data JDBC 的派生 {@code save} 只会把它包成 {@code DbActionExecutionException}。
 *
 * <p>时间按 {@link Timestamp} 绑定：核验时间与到期时间先由服务层算成绝对时刻再写入，
 * 读取时按同一口径还原，避免读写两侧各自换算。
 */
@Component
public class ReferenceQuoteRepository {

    private static final String INSERT_QUOTE = """
            INSERT INTO reference_quote (offer_id, source_url, currency, billing_mode, unit_price,
                                         fixed_fee, billing_quantity, mandatory_fee, verified_at, expires_at)
            VALUES (:offerId, :sourceUrl, :currency, :billingMode, :unitPrice,
                    :fixedFee, :billingQuantity, :mandatoryFee, :verifiedAt, :expiresAt)
            """;

    private static final String SELECT_COLUMNS = """
            SELECT id, offer_id, source_url, currency, billing_mode, unit_price,
                   fixed_fee, billing_quantity, mandatory_fee, verified_at, expires_at
            FROM reference_quote
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ReferenceQuoteRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 写入一条通过核验的参考报价并返回自增编号。
     *
     * @throws org.springframework.dao.DuplicateKeyException 同一方案同一核验时间已有报价
     */
    public long insert(ReferenceQuote quote) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("offerId", quote.getOfferId());
        params.addValue("sourceUrl", quote.getSourceUrl());
        params.addValue("currency", quote.getCurrency());
        params.addValue("billingMode", quote.getBillingMode());
        params.addValue("unitPrice", quote.getUnitPrice());
        params.addValue("fixedFee", quote.getFixedFee());
        params.addValue("billingQuantity", quote.getBillingQuantity());
        params.addValue("mandatoryFee", quote.getMandatoryFee());
        params.addValue("verifiedAt", Timestamp.from(quote.getVerifiedAt()));
        params.addValue("expiresAt", Timestamp.from(quote.getExpiresAt()));
        jdbcTemplate.update(INSERT_QUOTE, params, keyHolder, new String[]{"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "登记参考报价应返回自增编号").longValue();
    }

    /**
     * 读取方案当前最新的一条报价：按核验时间倒序，同一核验时间再按编号倒序，结果稳定可复现。
     *
     * <p>「最新」按核验时间定义（规格第 3 节：同一方案同一核验时间只有一份报价），
     * 与公开查询联查最新报价的口径一致。
     */
    public Optional<ReferenceQuote> findLatestByOfferId(long offerId) {
        List<ReferenceQuote> quotes = jdbcTemplate.query(
                SELECT_COLUMNS + " WHERE offer_id = :offerId ORDER BY verified_at DESC, id DESC LIMIT 1",
                new MapSqlParameterSource("offerId", offerId), this::mapQuote);
        return quotes.stream().findFirst();
    }

    public long countByOfferId(long offerId, String currency) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reference_quote WHERE offer_id = :offerId"
                        + currencyFilter(currency),
                new MapSqlParameterSource("offerId", offerId).addValue("currency", currency), Long.class);
    }

    public List<ReferenceQuote> findByOfferId(long offerId, String currency, int limit, long offset) {
        MapSqlParameterSource params = new MapSqlParameterSource("offerId", offerId)
                .addValue("currency", currency)
                .addValue("limit", limit)
                .addValue("offset", offset);
        return jdbcTemplate.query(
                SELECT_COLUMNS + " WHERE offer_id = :offerId" + currencyFilter(currency)
                        + " ORDER BY verified_at DESC, id DESC LIMIT :limit OFFSET :offset",
                params, this::mapQuote);
    }

    private String currencyFilter(String currency) {
        return currency == null ? "" : " AND currency = :currency";
    }

    /**
     * 按「方案 + 核验时间」读取报价，用于并发写入撞唯一约束后回读既有记录。
     */
    public Optional<ReferenceQuote> findByOfferIdAndVerifiedAt(long offerId, Instant verifiedAt) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("offerId", offerId);
        params.addValue("verifiedAt", Timestamp.from(verifiedAt));
        List<ReferenceQuote> quotes = jdbcTemplate.query(
                SELECT_COLUMNS + " WHERE offer_id = :offerId AND verified_at = :verifiedAt",
                params, this::mapQuote);
        return quotes.stream().findFirst();
    }

    /**
     * 行映射：本类使用未加别名的列名直接映射；{@link OfferRepository} 的联查把报价列加了
     * {@code quote_} 前缀以避免与方案列重名，两处列集合相同，改列时需同步。
     */
    private ReferenceQuote mapQuote(ResultSet rs, int rowNum) throws SQLException {
        ReferenceQuote quote = new ReferenceQuote();
        quote.setId(rs.getLong("id"));
        quote.setOfferId(rs.getLong("offer_id"));
        quote.setSourceUrl(rs.getString("source_url"));
        quote.setCurrency(rs.getString("currency"));
        quote.setBillingMode(rs.getString("billing_mode"));
        quote.setUnitPrice(rs.getBigDecimal("unit_price"));
        quote.setFixedFee(rs.getBigDecimal("fixed_fee"));
        quote.setBillingQuantity(rs.getBigDecimal("billing_quantity"));
        quote.setMandatoryFee(rs.getBigDecimal("mandatory_fee"));
        quote.setVerifiedAt(rs.getTimestamp("verified_at").toInstant());
        quote.setExpiresAt(rs.getTimestamp("expires_at").toInstant());
        return quote;
    }
}
