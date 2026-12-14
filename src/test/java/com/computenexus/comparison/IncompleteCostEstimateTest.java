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
 * 02 票验收：缺项时保留已知费用与待确认项（POST /api/v1/offers/{id}/cost-estimates）。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，全部请求走真实 HTTP，不带会话 Cookie。
 * 测试数据直接写入迁移后的表（platform / gpu_model / offer / reference_quote），
 * 每个用例前清空这四张表；时钟固定为 {@link #NOW}，使报价有效性判定可复现。
 *
 * <p>验收口径（比价规格第 2、4 节，承接 01 票已确认的金额与报价状态口径）：
 * 缺租用时长、缺必收项或缺有效报价时返回已知费用与待确认项，不输出完整预计总费用；
 * 缺失金额保留缺失，明确的 0 元按已知费用处理；历史报价可公开查看但不用于计算当前
 * 已知费用；没有任何可计算费用时按响应约定省略该字段；缺项时方案配置与已确认可用的
 * 官方租赁入口仍可查看；资料齐全时完整估算结果保持 01 票口径不变。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(IncompleteCostEstimateTest.FixedClockConfig.class)
class IncompleteCostEstimateTest {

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
    void missingDurationReturnsKnownCostWithoutTotal() throws Exception {
        OfferRow offer = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                new BigDecimal("5.00"), validQuote());

        HttpResponse<String> response = post("/api/v1/offers/" + offer.id() + "/cost-estimates", "{}");
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode data = dataOf(response);
        assertThat(data.path("offerId").asLong()).isEqualTo(offer.id());
        assertThat(data.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(data.path("currency").asText()).isEqualTo("CNY");
        assertThat(data.path("verifiedAt").asText()).isEqualTo("2026-12-11T22:00:00Z");
        // 缺租用时长：基础费用算不出来，已知费用只含固定费用与必收项。
        assertThat(data.has("estimatedTotalCost")).isFalse();
        assertThat(data.path("knownCost").decimalValue()).isEqualByComparingTo(new BigDecimal("35.00"));
        assertThat(pendingItemsOf(data)).containsExactlyInAnyOrder("租用时长");
    }

    @Test
    void missingMandatoryFeeReturnsKnownCostWithoutTotal() throws Exception {
        OfferRow offer = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                null, validQuote());

        // 时长与用量齐全、必收项缺失：已知费用含基础费用与固定费用 12.50×3×10+30.00=405.00。
        HttpResponse<String> response = post("/api/v1/offers/" + offer.id() + "/cost-estimates",
                "{\"durationHours\":10,\"quantity\":3}");
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode data = dataOf(response);
        assertThat(data.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(data.path("currency").asText()).isEqualTo("CNY");
        assertThat(data.path("verifiedAt").asText()).isEqualTo("2026-12-11T22:00:00Z");
        assertThat(data.has("estimatedTotalCost")).isFalse();
        assertThat(data.path("knownCost").decimalValue()).isEqualByComparingTo(new BigDecimal("405.00"));
        assertThat(pendingItemsOf(data)).containsExactlyInAnyOrder("必收项");
    }

    @Test
    void explicitZeroMandatoryFeeCountsAsKnownCost() throws Exception {
        OfferRow offer = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                BigDecimal.ZERO, validQuote());

        // 明确的 0 元必收项不是缺失：不计入待确认项，资料齐全时按完整估算 405.00 返回。
        JsonNode complete = dataOf(post("/api/v1/offers/" + offer.id() + "/cost-estimates",
                "{\"durationHours\":10,\"quantity\":3}"));
        assertThat(complete.path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("405.00"));
        assertThat(complete.has("knownCost")).isFalse();
        assertThat(complete.has("pendingItems")).isFalse();

        // 缺租用时长时，0 元必收项仍按已知费用计入：30.00 + 0.00 = 30.00。
        JsonNode partial = dataOf(post("/api/v1/offers/" + offer.id() + "/cost-estimates", "{}"));
        assertThat(partial.has("estimatedTotalCost")).isFalse();
        assertThat(partial.path("knownCost").decimalValue()).isEqualByComparingTo(new BigDecimal("30.00"));
        assertThat(pendingItemsOf(partial)).containsExactlyInAnyOrder("租用时长");
    }

    @Test
    void nothingComputableOmitsKnownCostField() throws Exception {
        // 固定费用与必收项都缺失且不带时长：没有任何可计算费用，按响应约定省略 knownCost。
        OfferRow offer = insertOfferWithQuote(new BigDecimal("12.50"), null, null, validQuote());

        JsonNode data = dataOf(post("/api/v1/offers/" + offer.id() + "/cost-estimates", "{}"));
        assertThat(data.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(data.has("estimatedTotalCost")).isFalse();
        assertThat(data.has("knownCost")).isFalse();
        assertThat(pendingItemsOf(data)).containsExactlyInAnyOrder("租用时长", "必收项");
    }

    @Test
    void missingMandatoryFeeKnownCostIsRoundedHalfUpOnceAtTheEnd() throws Exception {
        // 必收项缺失：12.50 × 3 × 1.45 = 54.375，加固定费用 30.00 = 84.375，
        // 已知费用与完整合计同样只在最后四舍五入一次到 84.38（中途截断会得到 84.37）。
        OfferRow offer = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                null, validQuote());

        JsonNode data = dataOf(post("/api/v1/offers/" + offer.id() + "/cost-estimates",
                "{\"durationHours\":1.45,\"quantity\":3}"));
        assertThat(data.has("estimatedTotalCost")).isFalse();
        assertThat(data.path("knownCost").asText()).isEqualTo("84.38");
        assertThat(pendingItemsOf(data)).containsExactlyInAnyOrder("必收项");
    }

    @Test
    void unknownBillingModeGoesToPendingItemsWithoutFailing() throws Exception {
        // 无法识别的计费方式：按已确认口径进入待确认项而不抛错，
        // 基础费用算不出来，已知费用只含固定费用与必收项 35.00。
        OfferRow offer = insertOfferWithQuote("PER_TOKEN", new BigDecimal("12.50"),
                new BigDecimal("30.00"), new BigDecimal("5.00"), validQuote());

        JsonNode data = dataOf(post("/api/v1/offers/" + offer.id() + "/cost-estimates",
                "{\"durationHours\":10}"));
        assertThat(data.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(data.has("estimatedTotalCost")).isFalse();
        assertThat(data.path("knownCost").decimalValue()).isEqualByComparingTo(new BigDecimal("35.00"));
        assertThat(pendingItemsOf(data)).containsExactlyInAnyOrder("计费方式");
    }

    @Test
    void perMachineMissingMandatoryFeeDoesNotMultiplyGpuCount() throws Exception {
        // 8 卡整机方案缺必收项：按整机默认 1 台，200.00 × 1 × 10 + 30.00 = 2030.00
        // （误乘方案卡数会得到 16030.00）。
        OfferRow offer = insertOfferWithQuote("PER_MACHINE_HOUR", new BigDecimal("200.00"),
                new BigDecimal("30.00"), null, validQuote());

        JsonNode data = dataOf(post("/api/v1/offers/" + offer.id() + "/cost-estimates",
                "{\"durationHours\":10}"));
        assertThat(data.has("estimatedTotalCost")).isFalse();
        assertThat(data.path("knownCost").decimalValue()).isEqualByComparingTo(new BigDecimal("2030.00"));
        assertThat(pendingItemsOf(data)).containsExactlyInAnyOrder("必收项");
    }

    @Test
    void historicalQuoteIsViewableButNotUsedForKnownCost() throws Exception {
        OfferRow offer = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                new BigDecimal("5.00"), expiredQuote());

        // 历史报价按 01 票确认口径不用于计算当前已知费用：只返回状态、币种与原核验时间。
        HttpResponse<String> response = post("/api/v1/offers/" + offer.id() + "/cost-estimates",
                "{\"durationHours\":10}");
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode data = dataOf(response);
        assertThat(data.path("quoteStatus").asText()).isEqualTo("HISTORICAL");
        assertThat(data.path("currency").asText()).isEqualTo("CNY");
        assertThat(data.path("verifiedAt").asText()).isEqualTo("2026-12-10T00:00:00Z");
        assertThat(data.has("estimatedTotalCost")).isFalse();
        assertThat(data.has("knownCost")).isFalse();
        assertThat(pendingItemsOf(data)).containsExactly("有效报价");

        // 历史报价仍可公开查看：方案详情中的报价视图保留金额与核验时间。
        JsonNode detail = dataOf(get("/api/v1/offers/" + offer.id()));
        assertThat(detail.path("latestQuote").path("status").asText()).isEqualTo("HISTORICAL");
        assertThat(detail.path("latestQuote").path("unitPrice").decimalValue())
                .isEqualByComparingTo(new BigDecimal("12.50"));
        assertThat(detail.path("latestQuote").path("verifiedAt").asText())
                .isEqualTo("2026-12-10T00:00:00Z");
    }

    @Test
    void offerWithoutQuoteReportsPendingValidQuote() throws Exception {
        OfferRow offerRow = insertOfferWithoutQuote();

        // 没有任何报价：待核验状态，待确认项为有效报价，不返回币种、核验时间或任何费用。
        JsonNode data = dataOf(post("/api/v1/offers/" + offerRow.id() + "/cost-estimates",
                "{\"durationHours\":10,\"quantity\":3}"));
        assertThat(data.path("quoteStatus").asText()).isEqualTo("PENDING_VERIFICATION");
        assertThat(data.has("currency")).isFalse();
        assertThat(data.has("verifiedAt")).isFalse();
        assertThat(data.has("estimatedTotalCost")).isFalse();
        assertThat(data.has("knownCost")).isFalse();
        assertThat(pendingItemsOf(data)).containsExactly("有效报价");
    }

    @Test
    void configurationAndRentalEntryRemainViewableWhileIncomplete() throws Exception {
        // 缺必收项的方案：配置与已确认可用的官方入口仍可查看。
        OfferRow missingMandatory = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                null, validQuote());
        assertConfigurationAndEntryViewable(missingMandatory);

        // 历史报价的方案：同样保留配置查看与官方入口跳转。
        OfferRow historical = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                new BigDecimal("5.00"), expiredQuote());
        assertConfigurationAndEntryViewable(historical);
    }

    @Test
    void completeDataStillProducesUnchangedFullEstimate() throws Exception {
        // 资料齐全的回归口径：12.50 × 3 × 10 + 30.00 + 5.00 = 410.00，与 01 票结果一致。
        OfferRow offer = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                new BigDecimal("5.00"), validQuote());

        JsonNode data = dataOf(post("/api/v1/offers/" + offer.id() + "/cost-estimates",
                "{\"durationHours\":10,\"quantity\":3}"));
        assertThat(data.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(data.path("currency").asText()).isEqualTo("CNY");
        assertThat(data.path("verifiedAt").asText()).isEqualTo("2026-12-11T22:00:00Z");
        assertThat(data.path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("410.00"));
        assertThat(data.has("knownCost")).isFalse();
        assertThat(data.has("pendingItems")).isFalse();
    }

    private void assertConfigurationAndEntryViewable(OfferRow offer) throws Exception {
        JsonNode detail = dataOf(get("/api/v1/offers/" + offer.id()));
        assertThat(detail.path("configuration").asText()).isEqualTo(CONFIG);
        assertThat(detail.path("entryStatus").asText()).isEqualTo("CONFIRMED_AVAILABLE");
        assertThat(detail.path("rentalEntryUrl").asText()).isEqualTo(offer.entryUrl());

        HttpResponse<String> redirect = get("/api/v1/offers/" + offer.id() + "/rental-entry");
        assertThat(redirect.statusCode()).isEqualTo(302);
        assertThat(redirect.headers().firstValue("Location"))
                .contains(offer.entryUrl());
    }

    /** 建方案时写入库内的编号与官方租赁入口地址，供验收断言使用。 */
    private record OfferRow(long id, String entryUrl) {
    }

    private Instant validQuote() {
        return NOW.minus(Duration.ofHours(2));
    }

    private Instant expiredQuote() {
        return NOW.minus(Duration.ofDays(2));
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

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .GET()
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private OfferRow insertOfferWithQuote(BigDecimal unitPrice, BigDecimal fixedFee,
                                          BigDecimal mandatoryFee, Instant verifiedAt) {
        return insertOfferWithQuote("PER_GPU_HOUR", unitPrice, fixedFee, mandatoryFee, verifiedAt);
    }

    private OfferRow insertOfferWithQuote(String billingMode, BigDecimal unitPrice, BigDecimal fixedFee,
                                          BigDecimal mandatoryFee, Instant verifiedAt) {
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
            statement.setString(3, "CNY");
            statement.setString(4, billingMode);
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
                + "VALUES (?, ?, ?, TRUE)", "缺项估算平台", sourceUrl, 24);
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
