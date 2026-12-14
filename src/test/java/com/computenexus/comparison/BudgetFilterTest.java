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
 * 05 票验收：按币种用本次输入的预算筛选可比较的有效方案（POST /api/v1/offer-comparisons）。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，全部请求走真实 HTTP，不带会话 Cookie。
 * 测试数据直接写入迁移后的表（platform / gpu_model / offer / reference_quote），
 * 每个用例前清空这四张表；时钟固定为 {@link #NOW}，使报价有效性判定可复现。
 *
 * <p>验收口径（比价规格第 2 节与本票确认口径）：请求接收本次预算金额与币种；
 * 只比较同币种、有效报价且预计总费用完整的方案，预计总费用小于或等于预算时标记
 * 符合，超过预算时标记不符合；缺费、待核验（无有效报价）、历史报价或币种不同的
 * 方案保留原展示并省略预算标记；配套要求 UNDETERMINED 不影响预算标记；
 * 预算金额与币种必须成对出现且金额大于 0，否则 400 / INVALID_INPUT；
 * 不读取团队预算，不做汇率换算。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(BudgetFilterTest.FixedClockConfig.class)
class BudgetFilterTest {

    /** 固定当前时刻：2026-12-12T00:00:00Z。 */
    private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");

    private static final String CONFIG = "AMD EPYC 7B13 64 vCPU / 512GB / 2TB NVMe";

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
    void budgetBoundariesMarkUnderEqualAndOver() throws Exception {
        // 三条同币种（CNY）、报价齐全的方案，预计总费用分别小于、等于、大于预算 100.00。
        // 费用口径与 01 票一致：单价 × 3 × 10 + 8.00 + 2.00。
        OfferRow under = insertOfferWithQuote(new BigDecimal("2.99"), new BigDecimal("8.00"),
                new BigDecimal("2.00"), "CNY", validQuote());
        OfferRow equal = insertOfferWithQuote(new BigDecimal("3.00"), new BigDecimal("8.00"),
                new BigDecimal("2.00"), "CNY", validQuote());
        OfferRow over = insertOfferWithQuote(new BigDecimal("3.01"), new BigDecimal("8.00"),
                new BigDecimal("2.00"), "CNY", validQuote());

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                ("{\"offerIds\":[%d,%d,%d],\"durationHours\":10,\"quantity\":3,"
                        + "\"budgetAmount\":100.00,\"budgetCurrency\":\"CNY\"}")
                        .formatted(over.id(), under.id(), equal.id()));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode data = dataOf(response);
        JsonNode offers = data.path("offers");
        assertThat(offers).hasSize(3);

        JsonNode rankings = data.path("priceRankings");
        assertThat(rankings).hasSize(1);
        assertThat(rankings.get(0).path("currency").asText()).isEqualTo("CNY");
        assertThat(rankings.get(0).path("entries"))
                .extracting(entry -> entry.path("offerId").asLong())
                .containsExactly(under.id(), equal.id(), over.id());

        assertThat(offers.get(0).path("offerId").asLong()).isEqualTo(over.id());
        assertThat(offers.get(0).path("cost").path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("100.30"));
        assertThat(offers.get(0).path("withinBudget").booleanValue())
                .as("超过预算应标记不符合").isFalse();
        assertThat(offers.get(0).path("withinBudget").isBoolean()).isTrue();
        assertThat(offers.get(1).path("offerId").asLong()).isEqualTo(under.id());
        assertThat(offers.get(1).path("cost").path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("99.70"));
        assertThat(offers.get(1).path("withinBudget").asBoolean())
                .as("小于预算应标记符合").isTrue();
        assertThat(offers.get(2).path("offerId").asLong()).isEqualTo(equal.id());
        assertThat(offers.get(2).path("cost").path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("100.00"));
        assertThat(offers.get(2).path("withinBudget").asBoolean())
                .as("等于预算应标记符合").isTrue();

        // 保留 3-3 原响应字段与顺序：新预算标记追加在 cost 之后。
        List<String> fieldNames = new ArrayList<>();
        offers.get(0).fieldNames().forEachRemaining(fieldNames::add);
        assertThat(fieldNames).containsExactly("offerId", "platformName", "gpuModelName",
                "gpuCount", "configuration", "entryStatus", "rentalEntryUrl", "cost", "withinBudget");
    }

    @Test
    void ineligibleOffersKeepOriginalViewWithoutBudgetMarker() throws Exception {
        // 缺费（必收项缺失）、历史报价、待核验（无报价）与异币种方案：保留原展示，省略预算标记。
        OfferRow missingFee = insertOfferWithQuote(new BigDecimal("2.99"), new BigDecimal("8.00"),
                null, "CNY", validQuote());
        OfferRow historical = insertOfferWithQuote(new BigDecimal("2.99"), new BigDecimal("8.00"),
                new BigDecimal("2.00"), "CNY", historicalQuote());
        OfferRow noQuote = insertOfferWithoutQuote();
        OfferRow otherCurrency = insertOfferWithQuote(new BigDecimal("2.99"), new BigDecimal("8.00"),
                new BigDecimal("2.00"), "CNY", validQuote());

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                ("{\"offerIds\":[%d,%d,%d,%d],\"durationHours\":10,\"quantity\":3,"
                        + "\"budgetAmount\":10000.00,\"budgetCurrency\":\"USD\"}")
                        .formatted(missingFee.id(), historical.id(), noQuote.id(), otherCurrency.id()));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode data = dataOf(response);
        JsonNode offers = data.path("offers");
        assertThat(offers).hasSize(4);

        JsonNode rankings = data.path("priceRankings");
        assertThat(rankings).hasSize(1);
        assertThat(rankings.get(0).path("currency").asText()).isEqualTo("CNY");
        assertThat(rankings.get(0).path("entries"))
                .extracting(entry -> entry.path("offerId").asLong())
                .containsExactly(otherCurrency.id());

        // 缺费方案：已知费用与待确认项照常返回，但没有预算标记。
        JsonNode missingFeeView = offers.get(0);
        assertThat(missingFeeView.path("cost").path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(missingFeeView.path("cost").has("estimatedTotalCost")).isFalse();
        assertThat(missingFeeView.path("cost").path("knownCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("97.70"));
        assertThat(missingFeeView.has("withinBudget")).isFalse();

        // 历史报价：报价状态照常返回，但没有预算标记。
        JsonNode historicalView = offers.get(1);
        assertThat(historicalView.path("cost").path("quoteStatus").asText()).isEqualTo("HISTORICAL");
        assertThat(historicalView.has("withinBudget")).isFalse();

        // 待核验（无有效报价）：待确认项照常返回，但没有预算标记。
        JsonNode noQuoteView = offers.get(2);
        assertThat(noQuoteView.path("cost").path("quoteStatus").asText()).isEqualTo("PENDING_VERIFICATION");
        assertThat(noQuoteView.has("withinBudget")).isFalse();

        // 币种不同：费用结果照常返回，但没有预算标记（不做汇率换算）。
        JsonNode otherCurrencyView = offers.get(3);
        assertThat(otherCurrencyView.path("cost").path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(otherCurrencyView.path("cost").path("currency").asText()).isEqualTo("CNY");
        assertThat(otherCurrencyView.has("withinBudget")).isFalse();

        // 省略标记的方案同样保留 3-3 原字段顺序，无预算字段。
        List<String> fieldNames = new ArrayList<>();
        historicalView.fieldNames().forEachRemaining(fieldNames::add);
        assertThat(fieldNames).doesNotContain("withinBudget");
    }

    @Test
    void undeterminedRequirementsDoNotAffectBudgetMarker() throws Exception {
        // 已确认口径：配套要求匹配结果一律 UNDETERMINED，不影响预算筛选资格。
        OfferRow offer = insertOfferWithQuote(new BigDecimal("2.99"), new BigDecimal("8.00"),
                new BigDecimal("2.00"), "CNY", validQuote());

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                ("{\"offerIds\":[%d],\"durationHours\":10,\"quantity\":3,"
                        + "\"budgetAmount\":100.00,\"budgetCurrency\":\"CNY\","
                        + "\"requiredConditions\":{\"minCpu\":\"64 vCPU\",\"minMemory\":\"512GB\"}}")
                        .formatted(offer.id()));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode offerView = dataOf(response).path("offers").get(0);

        assertThat(offerView.path("requirementMatches").get(0).path("result").asText())
                .isEqualTo("UNDETERMINED");
        assertThat(offerView.path("withinBudget").asBoolean())
                .as("UNDETERMINED 不影响预算标记").isTrue();
    }

    @Test
    void invalidBudgetInputIsRejected() throws Exception {
        // 预算金额与币种必须成对出现且金额大于 0：金额 0、负数、缺币种、缺金额、空币种均非法。
        OfferRow offer = insertOfferWithQuote(new BigDecimal("2.99"), new BigDecimal("8.00"),
                new BigDecimal("2.00"), "CNY", validQuote());
        String[] invalidBodies = {
                "{\"offerIds\":[%d],\"budgetAmount\":0,\"budgetCurrency\":\"CNY\"}".formatted(offer.id()),
                "{\"offerIds\":[%d],\"budgetAmount\":-5,\"budgetCurrency\":\"CNY\"}".formatted(offer.id()),
                "{\"offerIds\":[%d],\"budgetAmount\":100.00}".formatted(offer.id()),
                "{\"offerIds\":[%d],\"budgetCurrency\":\"CNY\"}".formatted(offer.id()),
                "{\"offerIds\":[%d],\"budgetAmount\":100.00,\"budgetCurrency\":\" \"}".formatted(offer.id())
        };
        for (String body : invalidBodies) {
            HttpResponse<String> response = post("/api/v1/offer-comparisons", body);
            assertThat(response.statusCode()).as("body=%s -> %s", body, response.body()).isEqualTo(400);
            JsonNode result = objectMapper.readTree(response.body());
            assertThat(result.path("code").asText()).isEqualTo("INVALID_INPUT");
        }
    }

    @Test
    void noBudgetMeansNoBudgetMarker() throws Exception {
        // 不提供预算时与 3-3 行为一致：即使费用齐全也不含预算标记。
        OfferRow offer = insertOfferWithQuote(new BigDecimal("2.99"), new BigDecimal("8.00"),
                new BigDecimal("2.00"), "CNY", validQuote());

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                "{\"offerIds\":[%d],\"durationHours\":10,\"quantity\":3}".formatted(offer.id()));
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode offerView = dataOf(response).path("offers").get(0);
        assertThat(offerView.path("cost").path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("99.70"));
        assertThat(offerView.has("withinBudget")).isFalse();
    }

    private Instant validQuote() {
        return NOW.minus(Duration.ofHours(2));
    }

    /** 历史报价：核验时间早于有效期外，到期时间已过。 */
    private Instant historicalQuote() {
        return NOW.minus(Duration.ofHours(25));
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

    /** 建方案时写入库内的编号与官方租赁入口地址，供验收断言使用。 */
    private record OfferRow(long id, String entryUrl) {
    }

    private OfferRow insertOfferWithQuote(BigDecimal unitPrice, BigDecimal fixedFee,
                                          BigDecimal mandatoryFee, String currency, Instant verifiedAt) {
        long platformId = insertPlatform("https://quote.example");
        long gpuModelId = insertGpuModel("https://vendor.example/a100");
        String slug = "a100x8-" + (++offerSequence);
        String entryUrl = "https://rent.example/entry/" + slug;
        jdbcTemplate.update("INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, "
                        + "source_url, rental_entry_url, entry_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                platformId, gpuModelId, 8, CONFIG,
                "https://quote.example/offers/" + slug, entryUrl, "CONFIRMED_AVAILABLE");
        Long offerId = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class,
                "https://quote.example/offers/" + slug);
        assertThat(offerId).isNotNull();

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
        return new OfferRow(offerId, entryUrl);
    }

    private OfferRow insertOfferWithoutQuote() {
        long platformId = insertPlatform("https://no-quote.example");
        long gpuModelId = insertGpuModel("https://vendor.example/a100");
        String slug = "a100x8-noquote-" + (++offerSequence);
        String entryUrl = "https://rent.example/entry/" + slug;
        jdbcTemplate.update("INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, "
                        + "source_url, rental_entry_url, entry_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                platformId, gpuModelId, 8, CONFIG,
                "https://no-quote.example/offers/" + slug, entryUrl, "CONFIRMED_AVAILABLE");
        Long offerId = jdbcTemplate.queryForObject("SELECT id FROM offer WHERE source_url = ?",
                Long.class, "https://no-quote.example/offers/" + slug);
        assertThat(offerId).isNotNull();
        return new OfferRow(offerId, entryUrl);
    }

    private long insertPlatform(String sourceUrl) {
        // 幂等插入：同一测试内多个方案复用同一平台记录，避免唯一约束冲突。
        jdbcTemplate.update("MERGE INTO platform (name, source_url, quote_validity_hours, mainland_china_verified) KEY (source_url) "
                + "VALUES (?, ?, ?, TRUE)", "对比平台", sourceUrl, 24);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM platform WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }

    private long insertGpuModel(String sourceUrl) {
        jdbcTemplate.update("MERGE INTO gpu_model (name, parameters, source_url) KEY (source_url) "
                + "VALUES (?, ?, ?)", "NVIDIA A100 80GB", "80GB HBM2e", sourceUrl);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM gpu_model WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }
}
