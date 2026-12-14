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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 01 票验收：公开估算算力方案的预计总费用（POST /api/v1/offers/{id}/cost-estimates）。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，全部请求不带会话 Cookie。
 * 测试数据直接写入迁移后的表（platform / gpu_model / offer / reference_quote），
 * 每个用例前清空这四张表；时钟固定为 {@link #NOW}，使报价有效性判定可复现。
 *
 * <p>金额口径（已确认）：
 * 基础费用 = 计费单价 × 用量 × 时长，按卡默认用量为方案卡数、按整机默认整机数为 1；
 * 固定费用与必收项均按整笔金额各计入一次；计费用量字段仅登记参考，估算不使用；
 * 中间计算保留精度，只在最终合计时四舍五入到两位小数。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(CostEstimateTest.FixedClockConfig.class)
class CostEstimateTest {

    /** 固定当前时刻：2026-12-12T00:00:00Z。 */
    private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");

    private static final String CONFIG_8_CARDS = "AMD EPYC 7B13 64 vCPU / 512GB / 2TB NVMe";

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
    void perCardEstimateMultipliesGpuCountUnitPriceAndDuration() throws Exception {
        long offerId = insertOfferWithQuote("PER_GPU_HOUR", 8, new BigDecimal("12.50"),
                new BigDecimal("30.00"), new BigDecimal("5.00"),
                NOW.minus(Duration.ofHours(2)), NOW.plus(Duration.ofHours(22)));

        // 显式用量 3 卡、10 小时：12.50 × 3 × 10 + 30.00 + 5.00 = 410.00。
        HttpResponse<String> explicit = post("/api/v1/offers/" + offerId + "/cost-estimates",
                "{\"durationHours\":10,\"quantity\":3}");
        assertThat(explicit.statusCode()).isEqualTo(200);
        JsonNode data = dataOf(explicit);
        assertThat(data.path("offerId").asLong()).isEqualTo(offerId);
        assertThat(data.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(data.path("currency").asText()).isEqualTo("CNY");
        assertThat(data.path("verifiedAt").asText()).isEqualTo("2026-12-11T22:00:00Z");
        assertThat(data.path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("410.00"));
        // 完整估算不携带缺项信息。
        assertThat(data.has("knownCost")).isFalse();
        assertThat(data.has("pendingItems")).isFalse();

        // 未带用量：按卡默认取方案卡数 8，12.50 × 8 × 10 + 35.00 = 1035.00。
        JsonNode defaulted = dataOf(post("/api/v1/offers/" + offerId + "/cost-estimates",
                "{\"durationHours\":10}"));
        assertThat(defaulted.path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("1035.00"));
    }

    @Test
    void perMachineEstimateNeverMultipliesGpuCount() throws Exception {
        // 8 卡整机方案：整机单价 200.00/台·时，误乘卡数会得到 16035.00 而非 2035.00。
        long offerId = insertOfferWithQuote("PER_MACHINE_HOUR", 8, new BigDecimal("200.00"),
                new BigDecimal("30.00"), new BigDecimal("5.00"),
                NOW.minus(Duration.ofHours(2)), NOW.plus(Duration.ofHours(22)));

        // 未带用量：整机数默认 1 台，200.00 × 1 × 10 + 30.00 + 5.00 = 2035.00。
        HttpResponse<String> defaulted = post("/api/v1/offers/" + offerId + "/cost-estimates",
                "{\"durationHours\":10}");
        assertThat(defaulted.statusCode()).isEqualTo(200);
        JsonNode data = dataOf(defaulted);
        assertThat(data.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(data.path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("2035.00"));

        // 显式租用 2 台整机：200.00 × 2 × 10 + 35.00 = 4035.00。
        JsonNode twoMachines = dataOf(post("/api/v1/offers/" + offerId + "/cost-estimates",
                "{\"durationHours\":10,\"quantity\":2}"));
        assertThat(twoMachines.path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("4035.00"));
    }

    @Test
    void totalIsRoundedHalfUpToTwoDecimalsOnceAtTheEnd() throws Exception {
        // 12.50 × 3 × 1.45 = 54.375，四舍五入到 54.38；中途截断会得到 54.37。
        long roundingOffer = insertOfferWithQuote("PER_GPU_HOUR", 8, new BigDecimal("12.50"),
                BigDecimal.ZERO, BigDecimal.ZERO,
                NOW.minus(Duration.ofHours(2)), NOW.plus(Duration.ofHours(22)));
        JsonNode rounded = dataOf(post("/api/v1/offers/" + roundingOffer + "/cost-estimates",
                "{\"durationHours\":1.45,\"quantity\":3}"));
        assertThat(rounded.path("estimatedTotalCost").asText()).isEqualTo("54.38");

        // 0.05 × 7 × 1.5 = 0.525，四舍五入到 0.53，最终结果始终保留两位小数。
        long smallOffer = insertOfferWithQuote("PER_GPU_HOUR", 4, new BigDecimal("0.05"),
                BigDecimal.ZERO, BigDecimal.ZERO,
                NOW.minus(Duration.ofHours(2)), NOW.plus(Duration.ofHours(22)));
        JsonNode small = dataOf(post("/api/v1/offers/" + smallOffer + "/cost-estimates",
                "{\"durationHours\":1.5,\"quantity\":7}"));
        assertThat(small.path("estimatedTotalCost").asText()).isEqualTo("0.53");
    }

    @Test
    void historicalAndPendingQuotesDoNotProduceCompleteEstimate() throws Exception {
        // 历史报价：金额与核验时间保留，但不出完整预计总费用。
        long historical = insertOfferWithQuote("PER_GPU_HOUR", 8, new BigDecimal("12.50"),
                new BigDecimal("30.00"), new BigDecimal("5.00"),
                NOW.minus(Duration.ofDays(2)), NOW.minus(Duration.ofDays(1)));
        HttpResponse<String> historicalResponse =
                post("/api/v1/offers/" + historical + "/cost-estimates", "{\"durationHours\":10}");
        assertThat(historicalResponse.statusCode()).isEqualTo(200);
        JsonNode historicalData = dataOf(historicalResponse);
        assertThat(historicalData.path("quoteStatus").asText()).isEqualTo("HISTORICAL");
        assertThat(historicalData.path("currency").asText()).isEqualTo("CNY");
        assertThat(historicalData.path("verifiedAt").asText()).isEqualTo("2026-12-10T00:00:00Z");
        assertThat(historicalData.has("estimatedTotalCost")).isFalse();
        assertThat(historicalData.path("pendingItems").isArray()).isTrue();
        assertThat(historicalData.path("pendingItems")).isNotEmpty();

        // 待核验报价：没有任何成功核验结果，连币种与核验时间都不返回。
        long pending = insertOfferWithoutQuote();
        JsonNode pendingData = dataOf(post("/api/v1/offers/" + pending + "/cost-estimates",
                "{\"durationHours\":10}"));
        assertThat(pendingData.path("quoteStatus").asText()).isEqualTo("PENDING_VERIFICATION");
        assertThat(pendingData.has("currency")).isFalse();
        assertThat(pendingData.has("verifiedAt")).isFalse();
        assertThat(pendingData.has("estimatedTotalCost")).isFalse();
        assertThat(pendingData.path("pendingItems")).isNotEmpty();
    }

    @Test
    void missingDurationReturnsKnownCostAndPendingItems() throws Exception {
        long offerId = insertOfferWithQuote("PER_GPU_HOUR", 8, new BigDecimal("12.50"),
                new BigDecimal("30.00"), new BigDecimal("5.00"),
                NOW.minus(Duration.ofHours(2)), NOW.plus(Duration.ofHours(22)));

        // 未带时长：基础费用无法计算，已知费用只含固定费用与必收项 35.00。
        HttpResponse<String> response = post("/api/v1/offers/" + offerId + "/cost-estimates", "{}");
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode data = dataOf(response);
        assertThat(data.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(data.has("estimatedTotalCost")).isFalse();
        assertThat(data.path("knownCost").decimalValue()).isEqualByComparingTo(new BigDecimal("35.00"));
        assertThat(data.path("pendingItems")).isNotEmpty();

        // 必收项缺失：已知费用含基础费用与固定费用，必收项进入待确认项（详细展示规则留给 02 票）。
        long missingMandatory = insertOfferWithQuote("PER_GPU_HOUR", 8, new BigDecimal("12.50"),
                new BigDecimal("30.00"), null,
                NOW.minus(Duration.ofHours(2)), NOW.plus(Duration.ofHours(22)));
        JsonNode partial = dataOf(post("/api/v1/offers/" + missingMandatory + "/cost-estimates",
                "{\"durationHours\":10,\"quantity\":3}"));
        assertThat(partial.has("estimatedTotalCost")).isFalse();
        assertThat(partial.path("knownCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("405.00"));
        assertThat(partial.path("pendingItems")).isNotEmpty();
    }

    @Test
    void invalidInputAndUnknownOfferReturnErrorContract() throws Exception {
        long offerId = insertOfferWithQuote("PER_GPU_HOUR", 8, new BigDecimal("12.50"),
                BigDecimal.ZERO, BigDecimal.ZERO,
                NOW.minus(Duration.ofHours(2)), NOW.plus(Duration.ofHours(22)));

        // 未知方案编号：404 / OFFER_NOT_FOUND。
        HttpResponse<String> missing = post("/api/v1/offers/999999/cost-estimates", "{\"durationHours\":10}");
        assertThat(missing.statusCode()).isEqualTo(404);
        JsonNode missingBody = objectMapper.readTree(missing.body());
        assertThat(missingBody.path("code").asText()).isEqualTo("OFFER_NOT_FOUND");
        assertThat(missingBody.path("message").asText()).isNotBlank();

        // 编号不是数字：输入非法，不是「不存在」。
        HttpResponse<String> notNumber = post("/api/v1/offers/not-a-number/cost-estimates", "{}");
        assertThat(notNumber.statusCode()).isEqualTo(400);
        assertThat(objectMapper.readTree(notNumber.body()).path("code").asText()).isEqualTo("INVALID_INPUT");

        // 非法时长与用量：必须大于 0。
        assertInvalidInput(post("/api/v1/offers/" + offerId + "/cost-estimates", "{\"durationHours\":0}"));
        assertInvalidInput(post("/api/v1/offers/" + offerId + "/cost-estimates", "{\"durationHours\":-1}"));
        assertInvalidInput(post("/api/v1/offers/" + offerId + "/cost-estimates", "{\"quantity\":0}"));
        assertInvalidInput(post("/api/v1/offers/" + offerId + "/cost-estimates", "{\"quantity\":-3}"));
    }

    private void assertInvalidInput(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("INVALID_INPUT");
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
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

    private long insertOfferWithQuote(String billingMode, int gpuCount, BigDecimal unitPrice,
                                      BigDecimal fixedFee, BigDecimal mandatoryFee,
                                      Instant verifiedAt, Instant expiresAt) {
        long platformId = insertPlatform("估算平台", "https://estimate.example");
        long gpuModelId = insertGpuModel("NVIDIA A100 80GB", "https://vendor.example/a100");
        String slug = "a100x" + gpuCount + "-" + (++offerSequence);
        jdbcTemplate.update("INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, "
                        + "source_url, rental_entry_url, entry_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                platformId, gpuModelId, gpuCount, CONFIG_8_CARDS,
                "https://estimate.example/offers/" + slug,
                "https://estimate.example/rent/" + slug, "CONFIRMED_AVAILABLE");
        Long offerId = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class,
                "https://estimate.example/offers/" + slug);
        assertThat(offerId).isNotNull();

        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO reference_quote (offer_id, source_url, currency, billing_mode, unit_price, "
                            + "fixed_fee, billing_quantity, mandatory_fee, verified_at, expires_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
            statement.setLong(1, offerId);
            statement.setString(2, "https://estimate.example/quotes/" + slug);
            statement.setString(3, "CNY");
            statement.setString(4, billingMode);
            statement.setBigDecimal(5, unitPrice);
            statement.setBigDecimal(6, fixedFee);
            // 计费用量仅登记参考，估算不使用；按方案卡数登记一个参考值。
            statement.setBigDecimal(7, new BigDecimal(gpuCount + ".0000"));
            statement.setBigDecimal(8, mandatoryFee);
            statement.setTimestamp(9, Timestamp.from(verifiedAt));
            statement.setTimestamp(10, Timestamp.from(expiresAt));
            return statement;
        });
        return offerId;
    }

    private long insertOfferWithoutQuote() {
        long platformId = insertPlatform("无报价平台", "https://no-quote.example");
        long gpuModelId = insertGpuModel("NVIDIA A100 80GB", "https://vendor.example/a100");
        jdbcTemplate.update("INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, "
                        + "source_url, rental_entry_url, entry_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                platformId, gpuModelId, 8, CONFIG_8_CARDS,
                "https://no-quote.example/offers/a100x8", null, "UNCONFIRMED");
        Long offerId = jdbcTemplate.queryForObject("SELECT id FROM offer WHERE source_url = ?",
                Long.class, "https://no-quote.example/offers/a100x8");
        assertThat(offerId).isNotNull();
        return offerId;
    }

    private long insertPlatform(String name, String sourceUrl) {
        // 幂等插入：同一测试内多个方案复用同一平台记录，避免唯一约束冲突。
        jdbcTemplate.update("MERGE INTO platform (name, source_url, quote_validity_hours, mainland_china_verified) KEY (source_url) "
                + "VALUES (?, ?, ?, TRUE)", name, sourceUrl, 24);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM platform WHERE source_url = ?", Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }

    private long insertGpuModel(String name, String sourceUrl) {
        jdbcTemplate.update("MERGE INTO gpu_model (name, parameters, source_url) KEY (source_url) "
                + "VALUES (?, ?, ?)", name, "80GB HBM2e", sourceUrl);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM gpu_model WHERE source_url = ?", Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }
}
