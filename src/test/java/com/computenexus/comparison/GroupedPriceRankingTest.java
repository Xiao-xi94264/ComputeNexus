package com.computenexus.comparison;

import com.computenexus.common.ClockProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 04 票验收：在可比范围内按预计总费用排名（POST /api/v1/offer-comparisons）。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，全部请求走真实 HTTP，不带会话 Cookie。
 * 测试数据直接写入迁移后的表（platform / gpu_model / offer / reference_quote），
 * 每个用例前清空这四张表；时钟固定为 {@link #NOW}，使报价有效性判定可复现。
 *
 * <p>验收口径（比价规格第 2、4、5 节、ADR 0006、0007、0008 与规格复核清单）：
 * 只在同 GPU 型号、同卡数、同币种之间排名；组内按预计总费用升序，同价按方案编号
 * 升序稳定排序；缺费（缺必收项）、无有效报价（待核验）与历史报价保留原对比列表展示，
 * 但不获得默认价格名次。用户明确的配套要求匹配结果沿用 03 票口径一律无法判定，
 * 经用户确认：无法判定不影响默认排名资格（无法判定不计达标也不计不达标）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(GroupedPriceRankingTest.FixedClockConfig.class)
class GroupedPriceRankingTest {

    /** 固定当前时刻：2026-12-12T00:00:00Z。 */
    private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");

    private static final String CONFIG = "AMD EPYC 7B13 64 vCPU / 512GB / 2TB NVMe";

    private static final String MODEL_A100 = "NVIDIA A100 80GB";

    private static final String MODEL_H800 = "NVIDIA H800 80GB";

    @TestConfiguration
    static class FixedClockConfig {

        @Bean
        @Primary
        ClockProvider fixedClockProvider() {
            return new ClockProvider(Clock.fixed(NOW, ZoneOffset.UTC));
        }
    }

    /** 同一测试内多次建方案时的唯一序号，保证来源链接不触发唯一约束。 */
    private int offerSequence = 0;

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeEach
    @AfterEach
    void cleanOfferTables() {
        // 共享 H2 内存库在测试类之间保留数据：按外键方向先清明细表。
        jdbcTemplate.update("DELETE FROM reference_quote");
        jdbcTemplate.update("DELETE FROM offer");
        jdbcTemplate.update("DELETE FROM gpu_model");
        jdbcTemplate.update("DELETE FROM platform");
    }

    @Test
    void sameGroupRanksCheapestFirst() throws Exception {
        // 同型号、同卡数、同币种的三条完整有效报价：组内按预计总费用升序排列。
        OfferRow costly = insertOffer(MODEL_A100, 8, "CNY",
                new BigDecimal("12.50"), new BigDecimal("30.00"), new BigDecimal("5.00"), validQuote());
        // 12.50 × 3 × 10 + 30.00 + 5.00 = 410.00
        OfferRow cheapest = insertOffer(MODEL_A100, 8, "CNY",
                new BigDecimal("2.00"), new BigDecimal("20.00"), new BigDecimal("20.00"), validQuote());
        // 2.00 × 3 × 10 + 20.00 + 20.00 = 100.00
        OfferRow middle = insertOffer(MODEL_A100, 8, "CNY",
                new BigDecimal("7.00"), new BigDecimal("30.00"), new BigDecimal("15.00"), validQuote());
        // 7.00 × 3 × 10 + 30.00 + 15.00 = 255.00

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                "{\"offerIds\":[%d,%d,%d],\"durationHours\":10,\"quantity\":3}"
                        .formatted(costly.id(), cheapest.id(), middle.id()));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode data = dataOf(response);

        // 原对比列表保持请求顺序不变。
        assertThat(offerIdsInOrder(data.path("offers")))
                .containsExactly(costly.id(), cheapest.id(), middle.id());

        // 同组报价按预计总费用从低到高：100.00 → 255.00 → 410.00。
        JsonNode group = soleGroup(data);
        assertThat(group.path("gpuModelName").asText()).isEqualTo(MODEL_A100);
        assertThat(group.path("gpuCount").asInt()).isEqualTo(8);
        assertThat(group.path("currency").asText()).isEqualTo("CNY");
        assertThat(entryIds(group)).containsExactly(cheapest.id(), middle.id(), costly.id());
        assertThat(entryCosts(group))
                .satisfiesExactly(
                        cost -> assertThat(cost).isEqualByComparingTo("100.00"),
                        cost -> assertThat(cost).isEqualByComparingTo("255.00"),
                        cost -> assertThat(cost).isEqualByComparingTo("410.00"));
    }

    @Test
    void equalTotalsTieBreakByOfferIdAscending() throws Exception {
        // 同组预计总费用相同时按方案编号升序稳定排序（规格第 5 节口径）。
        // 两方案均 5.00 × 3 × 10 + 10.00 + 5.00 = 165.00。
        OfferRow first = insertOffer(MODEL_A100, 8, "CNY",
                new BigDecimal("5.00"), new BigDecimal("10.00"), new BigDecimal("5.00"), validQuote());
        OfferRow second = insertOffer(MODEL_A100, 8, "CNY",
                new BigDecimal("5.00"), new BigDecimal("10.00"), new BigDecimal("5.00"), validQuote());

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                "{\"offerIds\":[%d,%d],\"durationHours\":10,\"quantity\":3}"
                        .formatted(second.id(), first.id()));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode data = dataOf(response);

        JsonNode group = soleGroup(data);
        // 同价不按请求顺序（此处请求把后建编号放在前面），而按编号升序。
        assertThat(entryIds(group)).containsExactly(first.id(), second.id());
        assertThat(entryCosts(group)).satisfiesExactly(
                cost -> assertThat(cost).isEqualByComparingTo("165.00"),
                cost -> assertThat(cost).isEqualByComparingTo("165.00"));
    }

    @Test
    void groupsByModelCountAndCurrency() throws Exception {
        // 型号、卡数、币种任一不同即不在同一可比范围：各自分组，组内独立升序。
        OfferRow a100x8Cheap = insertOffer(MODEL_A100, 8, "CNY",
                new BigDecimal("2.00"), new BigDecimal("20.00"), new BigDecimal("20.00"), validQuote());
        OfferRow a100x8Costly = insertOffer(MODEL_A100, 8, "CNY",
                new BigDecimal("5.00"), new BigDecimal("20.00"), new BigDecimal("30.00"), validQuote());
        // 5.00 × 3 × 10 + 20.00 + 30.00 = 200.00
        OfferRow a100x4 = insertOffer(MODEL_A100, 4, "CNY",
                new BigDecimal("3.00"), new BigDecimal("10.00"), new BigDecimal("10.00"), validQuote());
        // 3.00 × 3 × 10 + 10.00 + 10.00 = 110.00
        OfferRow h800x8 = insertOffer(MODEL_H800, 8, "CNY",
                new BigDecimal("1.50"), new BigDecimal("5.00"), new BigDecimal("5.00"), validQuote());
        // 1.50 × 3 × 10 + 5.00 + 5.00 = 55.00
        OfferRow a100x8Usd = insertOffer(MODEL_A100, 8, "USD",
                new BigDecimal("20.00"), null, new BigDecimal("10.00"), validQuote());
        // 20.00 × 3 × 10 + 10.00 = 610.00

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                "{\"offerIds\":[%d,%d,%d,%d,%d],\"durationHours\":10,\"quantity\":3}"
                        .formatted(a100x8Costly.id(), a100x8Cheap.id(), a100x4.id(), h800x8.id(), a100x8Usd.id()));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode data = dataOf(response);

        JsonNode groups = data.path("priceRankings");
        assertThat(groups).hasSize(4);

        JsonNode a100x8Group = groups.get(0);
        assertThat(a100x8Group.path("gpuModelName").asText()).isEqualTo(MODEL_A100);
        assertThat(a100x8Group.path("gpuCount").asInt()).isEqualTo(8);
        assertThat(a100x8Group.path("currency").asText()).isEqualTo("CNY");
        assertThat(entryIds(a100x8Group)).containsExactly(a100x8Cheap.id(), a100x8Costly.id());

        JsonNode a100x4Group = groups.get(1);
        assertThat(a100x4Group.path("gpuModelName").asText()).isEqualTo(MODEL_A100);
        assertThat(a100x4Group.path("gpuCount").asInt()).isEqualTo(4);
        assertThat(a100x4Group.path("currency").asText()).isEqualTo("CNY");
        assertThat(entryIds(a100x4Group)).containsExactly(a100x4.id());

        JsonNode h800x8Group = groups.get(2);
        assertThat(h800x8Group.path("gpuModelName").asText()).isEqualTo(MODEL_H800);
        assertThat(h800x8Group.path("gpuCount").asInt()).isEqualTo(8);
        assertThat(h800x8Group.path("currency").asText()).isEqualTo("CNY");
        assertThat(entryIds(h800x8Group)).containsExactly(h800x8.id());

        JsonNode usdGroup = groups.get(3);
        assertThat(usdGroup.path("gpuModelName").asText()).isEqualTo(MODEL_A100);
        assertThat(usdGroup.path("gpuCount").asInt()).isEqualTo(8);
        assertThat(usdGroup.path("currency").asText()).isEqualTo("USD");
        assertThat(entryIds(usdGroup)).containsExactly(a100x8Usd.id());
    }

    @Test
    void incompleteOffersStayVisibleWithoutRank() throws Exception {
        // 缺必收项、历史报价、无报价（待核验）都保留原对比列表展示，但不获得默认价格名次。
        OfferRow ranked = insertOffer(MODEL_A100, 8, "CNY",
                new BigDecimal("2.00"), new BigDecimal("20.00"), new BigDecimal("20.00"), validQuote());
        OfferRow missingFee = insertOffer(MODEL_A100, 8, "CNY",
                new BigDecimal("2.00"), new BigDecimal("20.00"), null, validQuote());
        OfferRow historical = insertOffer(MODEL_A100, 8, "CNY",
                new BigDecimal("2.00"), new BigDecimal("20.00"), new BigDecimal("20.00"), expiredQuote());
        OfferRow pending = insertOfferWithoutQuote(MODEL_A100, 8);

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                "{\"offerIds\":[%d,%d,%d,%d],\"durationHours\":10,\"quantity\":3}"
                        .formatted(ranked.id(), missingFee.id(), historical.id(), pending.id()));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode data = dataOf(response);

        // 原对比列表顺序与展示全部保留：配置照常并排返回。
        assertThat(offerIdsInOrder(data.path("offers")))
                .containsExactly(ranked.id(), missingFee.id(), historical.id(), pending.id());

        // 价格排名只有一个组，且只含费用完整、报价有效的方案。
        JsonNode group = soleGroup(data);
        assertThat(entryIds(group)).containsExactly(ranked.id());

        // 缺必收项：已知费用与待确认项照常返回（02 票口径），无预计总费用。
        JsonNode missingFeeCost = costOf(data, missingFee.id());
        assertThat(missingFeeCost.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(missingFeeCost.has("estimatedTotalCost")).isFalse();
        assertThat(missingFeeCost.path("knownCost").decimalValue()).isEqualByComparingTo("80.00");
        assertThat(pendingItemsOf(missingFeeCost)).containsExactly("必收项");

        // 历史报价与无报价：返回待确认项「有效报价」，不参与排名。
        JsonNode historicalCost = costOf(data, historical.id());
        assertThat(historicalCost.path("quoteStatus").asText()).isEqualTo("HISTORICAL");
        assertThat(pendingItemsOf(historicalCost)).containsExactly("有效报价");
        JsonNode pendingCost = costOf(data, pending.id());
        assertThat(pendingCost.path("quoteStatus").asText()).isEqualTo("PENDING_VERIFICATION");
        assertThat(pendingItemsOf(pendingCost)).containsExactly("有效报价");
    }

    @Test
    void undeterminedRequirementsDoNotBlockRanking() throws Exception {
        // 经用户确认的口径：配套要求匹配结果无法判定（03 票口径），
        // 不计达标也不计不达标，因此不影响默认排名资格。
        OfferRow ranked = insertOffer(MODEL_A100, 8, "CNY",
                new BigDecimal("2.00"), new BigDecimal("20.00"), new BigDecimal("20.00"), validQuote());

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                ("{\"offerIds\":[%d],\"durationHours\":10,\"quantity\":3,"
                        + "\"requiredConditions\":{\"minMemory\":\"512GB\"}}")
                        .formatted(ranked.id()));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode data = dataOf(response);

        assertThat(data.path("offers").get(0).path("requirementMatches").get(0)
                .path("result").asText()).isEqualTo("UNDETERMINED");
        assertThat(entryIds(soleGroup(data))).containsExactly(ranked.id());
    }

    private Instant validQuote() {
        return NOW.minus(Duration.ofHours(2));
    }

    private Instant expiredQuote() {
        // 核验于 48 小时前、有效期 24 小时：已到期，成为历史报价。
        return NOW.minus(Duration.ofHours(48));
    }

    private JsonNode soleGroup(JsonNode data) {
        JsonNode groups = data.path("priceRankings");
        assertThat(groups).as("priceRankings 应存在且只有一个可比范围组").hasSize(1);
        return groups.get(0);
    }

    private List<Long> offerIdsInOrder(JsonNode offers) {
        List<Long> ids = new ArrayList<>();
        offers.forEach(offer -> ids.add(offer.path("offerId").asLong()));
        return ids;
    }

    private List<Long> entryIds(JsonNode group) {
        List<Long> ids = new ArrayList<>();
        group.path("entries").forEach(entry -> ids.add(entry.path("offerId").asLong()));
        return ids;
    }

    private List<BigDecimal> entryCosts(JsonNode group) {
        List<BigDecimal> costs = new ArrayList<>();
        group.path("entries").forEach(entry -> costs.add(entry.path("estimatedTotalCost").decimalValue()));
        return costs;
    }

    private JsonNode costOf(JsonNode data, long offerId) {
        for (JsonNode offer : data.path("offers")) {
            if (offer.path("offerId").asLong() == offerId) {
                return offer.path("cost");
            }
        }
        throw new AssertionError("对比列表中找不到方案 " + offerId);
    }

    private List<String> pendingItemsOf(JsonNode data) {
        List<String> items = new ArrayList<>();
        data.path("pendingItems").forEach(item -> items.add(item.asText()));
        return items;
    }

    private JsonNode dataOf(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        return body.path("data");
    }

    private HttpResponse<String> post(String path, String jsonBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** 建方案时写入库内的编号，供验收断言使用。 */
    private record OfferRow(long id) {
    }

    private OfferRow insertOffer(String gpuModelName, int gpuCount, String currency,
                                 BigDecimal unitPrice, BigDecimal fixedFee, BigDecimal mandatoryFee,
                                 Instant verifiedAt) {
        long platformId = insertPlatform();
        long gpuModelId = insertGpuModel(gpuModelName);
        String slug = "offer-" + (++offerSequence);
        jdbcTemplate.update("INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, "
                        + "source_url, rental_entry_url, entry_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                platformId, gpuModelId, gpuCount, CONFIG,
                "https://quote.example/offers/" + slug, "https://rent.example/entry/" + slug,
                "CONFIRMED_AVAILABLE");
        Long offerId = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class,
                "https://quote.example/offers/" + slug);
        assertThat(offerId).isNotNull();

        // verifiedAt 为空表示无报价记录（待核验）；有报价时有效期 24 小时，
        // verifiedAt 早于 NOW 且 expires_at 晚于 NOW 为有效，早于 NOW 为历史报价。
        if (verifiedAt != null) {
            jdbcTemplate.update(connection -> {
                PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO reference_quote (offer_id, source_url, currency, billing_mode, unit_price, "
                                + "fixed_fee, billing_quantity, mandatory_fee, verified_at, expires_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
                statement.setLong(1, offerId);
                statement.setString(2, "https://quote.example/quotes/" + slug);
                statement.setString(3, currency);
                statement.setString(4, "PER_GPU_HOUR");
                statement.setBigDecimal(5, unitPrice);
                statement.setBigDecimal(6, fixedFee);
                // 计费用量仅登记参考，估算不使用。
                statement.setBigDecimal(7, new BigDecimal("8.0000"));
                statement.setBigDecimal(8, mandatoryFee);
                statement.setTimestamp(9, Timestamp.from(verifiedAt));
                statement.setTimestamp(10, Timestamp.from(verifiedAt.plus(Duration.ofHours(24))));
                return statement;
            });
        }
        return new OfferRow(offerId);
    }

    private OfferRow insertOfferWithoutQuote(String gpuModelName, int gpuCount) {
        return insertOffer(gpuModelName, gpuCount, "CNY", null, null, null, null);
    }

    private long insertPlatform() {
        // 每个方案使用独立平台来源链接，避免唯一约束冲突。
        String sourceUrl = "https://quote.example/platform/" + (++offerSequence);
        jdbcTemplate.update("INSERT INTO platform (name, source_url, quote_validity_hours) VALUES (?, ?, ?)",
                "对比平台", sourceUrl, 24);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM platform WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }

    private long insertGpuModel(String gpuModelName) {
        // 同型号复用同一条 gpu_model 记录（按来源链接幂等）。
        String sourceUrl = "https://vendor.example/" + gpuModelName.replace(' ', '-').toLowerCase();
        jdbcTemplate.update("MERGE INTO gpu_model (name, parameters, source_url) KEY (source_url) "
                + "VALUES (?, ?, ?)", gpuModelName, "80GB HBM2e", sourceUrl);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM gpu_model WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }
}
