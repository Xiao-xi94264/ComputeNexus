package com.computenexus.mapper;

import com.computenexus.common.DomesticCurrency;
import com.computenexus.domain.Offer;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.ReferenceQuote;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * 算力租赁方案只读仓储。
 *
 * <p>公开列表需要按 GPU 型号、卡数筛选并分页，详情需要联查平台与 GPU 型号，
 * 因此使用显式 SQL 而不是派生的查询方法；方案与报价的写入（登记、维护、导入）留给后续票，
 * 届时在本类旁新增写入仓储，表结构已按规格第 3 节预留。
 *
 * <p>列表与详情都用「最新报价」联查：同一方案按核验时间取最新一条，
 * 没有配对的更新记录时才保留当前行，因此一条 SQL 即可得到方案与其最新报价，避免逐条回查。
 */
@Component
public class OfferRepository {

    private static final String SELECT_WITH_LATEST_QUOTE = """
            SELECT o.id, o.gpu_count, o.configuration, o.source_url, o.rental_entry_url, o.entry_status,
                   p.name AS platform_name,
                   g.name AS gpu_model_name,
                   q.id AS quote_id, q.offer_id AS quote_offer_id, q.source_url AS quote_source_url,
                   q.currency, q.billing_mode, q.unit_price, q.fixed_fee, q.billing_quantity,
                   q.mandatory_fee, q.verified_at, q.expires_at
            """;

    static final String JOIN_LATEST_QUOTE = """
            LEFT JOIN reference_quote q ON q.offer_id = o.id
                 AND NOT EXISTS (SELECT 1 FROM reference_quote newer
                                 WHERE newer.offer_id = o.id AND newer.verified_at > q.verified_at)
            """;

    static final String PUBLIC_ELIGIBILITY =
            "p.mainland_china_verified = TRUE AND (q.id IS NULL OR q.currency = :currency)";

    private static final String FROM_WITH_LATEST_QUOTE = """
            FROM offer o
            JOIN platform p ON p.id = o.platform_id
            JOIN gpu_model g ON g.id = o.gpu_model_id
            """ + JOIN_LATEST_QUOTE;

    private static final String PUBLIC_SCOPE = " WHERE " + PUBLIC_ELIGIBILITY;

    private static final String SELECT_OFFER = SELECT_WITH_LATEST_QUOTE + FROM_WITH_LATEST_QUOTE;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public OfferRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 按筛选条件取一页公开方案，按方案编号升序排列以保证翻页稳定。
     *
     * @param gpuModel GPU 型号名称，为空表示不筛选
     * @param gpuCount 卡数，为空表示不筛选
     * @param limit    本页最多返回条数
     * @param offset   跳过的记录数，用 long 避免页码过大时溢出
     */
    public List<Offer> findPublicOffers(String gpuModel, Integer gpuCount, int limit, long offset) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        StringBuilder sql = new StringBuilder(SELECT_OFFER)
                .append(filterClause(gpuModel, gpuCount, params))
                .append(" ORDER BY o.id LIMIT :limit OFFSET :offset");
        params.addValue("limit", limit);
        params.addValue("offset", offset);
        return jdbcTemplate.query(sql.toString(), params, this::mapOffer);
    }

    /**
     * 统计同一筛选条件下的公开方案总数，用于计算分页信息。
     */
    public long countPublicOffers(String gpuModel, Integer gpuCount) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String sql = "SELECT COUNT(*) " + FROM_WITH_LATEST_QUOTE + filterClause(gpuModel, gpuCount, params);
        Long total = jdbcTemplate.queryForObject(sql, params, Long.class);
        return total == null ? 0L : total;
    }

    /**
     * 按编号读取单个方案及其最新报价；编号不存在时返回空。
     */
    public Optional<Offer> findOffer(long offerId) {
        return findOffer(offerId, false);
    }

    public Optional<Offer> findPublicOffer(long offerId) {
        return findOffer(offerId, true);
    }

    private Optional<Offer> findOffer(long offerId, boolean publicOnly) {
        String scope = publicOnly ? PUBLIC_SCOPE + " AND" : " WHERE";
        var params = new MapSqlParameterSource("offerId", offerId).addValue("currency", DomesticCurrency.CNY);
        return jdbcTemplate.query(SELECT_OFFER + scope + " o.id = :offerId", params, this::mapOffer)
                .stream().findFirst();
    }

    /**
     * 读取全部方案及其最新报价，按方案编号升序。
     *
     * <p>供 AI 推荐在一次请求中筛选全部候选：规格未给推荐条数固定值，只按方案编号
     * 稳定排序，重复请求可核对同一顺序。
     */
    public List<Offer> findAllWithLatestQuote() {
        return jdbcTemplate.query(SELECT_OFFER + PUBLIC_SCOPE + " ORDER BY o.id",
                new MapSqlParameterSource("currency", DomesticCurrency.CNY), this::mapOffer);
    }

    public boolean existsById(long offerId) {
        return jdbcTemplate.queryForObject("SELECT EXISTS (SELECT 1 FROM offer WHERE id = :offerId)",
                new MapSqlParameterSource("offerId", offerId), Boolean.class);
    }

    private String filterClause(String gpuModel, Integer gpuCount, MapSqlParameterSource params) {
        StringBuilder clause = new StringBuilder(PUBLIC_SCOPE);
        params.addValue("currency", DomesticCurrency.CNY);
        if (gpuModel != null) {
            clause.append(" AND g.name = :gpuModel");
            params.addValue("gpuModel", gpuModel);
        }
        if (gpuCount != null) {
            clause.append(" AND o.gpu_count = :gpuCount");
            params.addValue("gpuCount", gpuCount);
        }
        return clause.toString();
    }

    private Offer mapOffer(ResultSet rs, int rowNum) throws SQLException {
        Offer offer = new Offer();
        offer.setId(rs.getLong("id"));
        offer.setPlatformName(rs.getString("platform_name"));
        offer.setGpuModelName(rs.getString("gpu_model_name"));
        offer.setGpuCount(rs.getInt("gpu_count"));
        offer.setConfiguration(rs.getString("configuration"));
        offer.setSourceUrl(rs.getString("source_url"));
        offer.setRentalEntryUrl(rs.getString("rental_entry_url"));
        offer.setEntryStatus(OfferEntryStatus.valueOf(rs.getString("entry_status")));

        long quoteId = rs.getLong("quote_id");
        if (!rs.wasNull()) {
            offer.setLatestQuote(mapQuote(rs, quoteId));
        }
        return offer;
    }

    private ReferenceQuote mapQuote(ResultSet rs, long quoteId) throws SQLException {
        ReferenceQuote quote = new ReferenceQuote();
        quote.setId(quoteId);
        quote.setOfferId(rs.getLong("quote_offer_id"));
        quote.setSourceUrl(rs.getString("quote_source_url"));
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
