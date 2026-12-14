package com.computenexus.offers;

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
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 01 票验收：未登录用户公开查看算力租赁方案列表与详情。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，全部请求不带会话 Cookie。
 * 测试数据直接写入迁移后的表（platform / gpu_model / offer / reference_quote），
 * 不并入正式种子数据；每个用例前清空这四张表。
 *
 * <p>时钟固定为 {@link #NOW}，报价到期边界与「原核验时间」按固定时刻写入，
 * 使到期判定、核验时间和展示状态都可复现。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PublicOfferViewsTest.FixedClockConfig.class)
class PublicOfferViewsTest {

    /** 固定当前时刻：2026-12-12T00:00:00Z。 */
    private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");

    private static final String CONFIG_8_CARDS = "AMD EPYC 7B13 64 vCPU / 512GB / 2TB NVMe";

    private static final String CONFIG_4_CARDS = "AMD EPYC 7B13 32 vCPU / 256GB / 1TB NVMe";

    @TestConfiguration
    static class FixedClockConfig {

        @Bean
        @Primary
        ClockProvider fixedClockProvider() {
            return new ClockProvider(Clock.fixed(NOW, ZoneOffset.UTC));
        }
    }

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
    void anonymousListShowsPublicOffersConfigurationQuoteStatusAndPaging() throws Exception {
        long platformId = insertPlatform("平台甲", "https://platform-a.example", 24);
        long a100 = insertGpuModel("NVIDIA A100 80GB", "80GB HBM2e", "https://vendor.example/a100");
        long h100 = insertGpuModel("NVIDIA H100 80GB", "80GB HBM3", "https://vendor.example/h100");

        long validOffer = insertOffer(platformId, a100, 8, CONFIG_8_CARDS,
                "https://platform-a.example/offers/a100x8", "https://platform-a.example/rent/a100x8",
                "CONFIRMED_AVAILABLE");
        long pendingOffer = insertOffer(platformId, a100, 4, CONFIG_4_CARDS,
                "https://platform-a.example/offers/a100x4", null, "UNCONFIRMED");
        long expiredOffer = insertOffer(platformId, h100, 8, CONFIG_8_CARDS,
                "https://platform-a.example/offers/h100x8", "https://platform-a.example/rent/h100x8",
                "CONFIRMED_AVAILABLE");

        insertQuote(validOffer, "https://platform-a.example/quotes/a100x8", "CNY", "PER_GPU_HOUR",
                new BigDecimal("12.50"), new BigDecimal("30.00"), new BigDecimal("8.0000"),
                new BigDecimal("5.00"), NOW.minus(Duration.ofHours(2)), NOW.plus(Duration.ofHours(22)));
        insertQuote(expiredOffer, "https://platform-a.example/quotes/h100x8", "CNY", "PER_GPU_HOUR",
                new BigDecimal("28.00"), BigDecimal.ZERO, new BigDecimal("8.0000"),
                BigDecimal.ZERO, NOW.minus(Duration.ofDays(3)), NOW.minus(Duration.ofDays(2)));

        // 未登录、无任何 Cookie 即可读到公开列表。
        HttpResponse<String> response = get("/api/v1/offers");
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");

        JsonNode data = body.path("data");
        assertThat(data.path("page").asInt()).isEqualTo(1);
        assertThat(data.path("pageSize").asInt()).isEqualTo(20);
        assertThat(data.path("totalItems").asLong()).isEqualTo(3);
        assertThat(data.path("totalPages").asInt()).isEqualTo(1);

        JsonNode items = data.path("items");
        assertThat(items.isArray()).isTrue();
        assertThat(items).hasSize(3);
        // 稳定顺序：按方案编号升序。
        assertThat(items.get(0).path("offerId").asLong()).isEqualTo(validOffer);
        assertThat(items.get(1).path("offerId").asLong()).isEqualTo(pendingOffer);
        assertThat(items.get(2).path("offerId").asLong()).isEqualTo(expiredOffer);

        JsonNode first = items.get(0);
        assertThat(first.path("platformName").asText()).isEqualTo("平台甲");
        assertThat(first.path("gpuModel").asText()).isEqualTo("NVIDIA A100 80GB");
        assertThat(first.path("gpuCount").asInt()).isEqualTo(8);
        assertThat(first.path("configuration").asText()).isEqualTo(CONFIG_8_CARDS);
        assertThat(first.path("sourceUrl").asText())
                .isEqualTo("https://platform-a.example/offers/a100x8");
        assertThat(first.path("entryStatus").asText()).isEqualTo("CONFIRMED_AVAILABLE");
        assertThat(first.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(first.path("quoteVerifiedAt").asText()).isEqualTo("2026-12-11T22:00:00Z");
        // 列表只给报价状态与核验时间；价格与到期时间只在详情展示。
        assertThat(first.has("quoteExpiresAt")).isFalse();
        assertThat(first.has("unitPrice")).isFalse();
        assertThat(first.has("currency")).isFalse();

        // 待核验报价：状态明确，且没有核验时间。
        JsonNode second = items.get(1);
        assertThat(second.path("quoteStatus").asText()).isEqualTo("PENDING_VERIFICATION");
        assertThat(second.has("quoteVerifiedAt")).isFalse();
        assertThat(second.path("entryStatus").asText()).isEqualTo("UNCONFIRMED");

        // 已到期报价在列表中就展示为历史报价。
        assertThat(items.get(2).path("quoteStatus").asText()).isEqualTo("HISTORICAL");

        // GPU 型号筛选。
        JsonNode byModel = dataOf(get("/api/v1/offers?gpuModel=" + encode("NVIDIA A100 80GB")));
        assertThat(byModel.path("totalItems").asLong()).isEqualTo(2);
        assertThat(byModel.path("items")).hasSize(2);

        // 卡数筛选。
        JsonNode byCount = dataOf(get("/api/v1/offers?gpuCount=8"));
        assertThat(byCount.path("totalItems").asLong()).isEqualTo(2);
        assertThat(byCount.path("items").get(0).path("offerId").asLong()).isEqualTo(validOffer);
        assertThat(byCount.path("items").get(1).path("offerId").asLong()).isEqualTo(expiredOffer);

        // 型号与卡数同时筛选。
        JsonNode byBoth = dataOf(get("/api/v1/offers?gpuModel=" + encode("NVIDIA A100 80GB") + "&gpuCount=8"));
        assertThat(byBoth.path("totalItems").asLong()).isEqualTo(1);
        assertThat(byBoth.path("items").get(0).path("offerId").asLong()).isEqualTo(validOffer);

        // 无匹配结果：200，空页，总页数为 0。
        JsonNode empty = dataOf(get("/api/v1/offers?gpuModel=" + encode("不存在的型号")));
        assertThat(empty.path("totalItems").asLong()).isZero();
        assertThat(empty.path("totalPages").asInt()).isZero();
        assertThat(empty.path("items")).isEmpty();

        // 分页边界：第二页只剩一条。
        JsonNode secondPage = dataOf(get("/api/v1/offers?page=2&pageSize=2"));
        assertThat(secondPage.path("page").asInt()).isEqualTo(2);
        assertThat(secondPage.path("pageSize").asInt()).isEqualTo(2);
        assertThat(secondPage.path("totalItems").asLong()).isEqualTo(3);
        assertThat(secondPage.path("totalPages").asInt()).isEqualTo(2);
        assertThat(secondPage.path("items")).hasSize(1);
        assertThat(secondPage.path("items").get(0).path("offerId").asLong()).isEqualTo(expiredOffer);

        // 超出分页参数范围或非数字：400 / INVALID_INPUT。
        assertInvalidInput(get("/api/v1/offers?page=0"));
        assertInvalidInput(get("/api/v1/offers?page=-1"));
        assertInvalidInput(get("/api/v1/offers?pageSize=0"));
        assertInvalidInput(get("/api/v1/offers?pageSize=101"));
        assertInvalidInput(get("/api/v1/offers?page=abc"));
        assertInvalidInput(get("/api/v1/offers?pageSize=abc"));
        assertInvalidInput(get("/api/v1/offers?gpuCount=abc"));
        assertInvalidInput(get("/api/v1/offers?gpuCount=0"));
    }

    @Test
    void detailReadsSourceLinkVerificationTimeAndEntryFromDatabase() throws Exception {
        long platformId = insertPlatform("平台乙", "https://platform-b.example", 24);
        long gpuModelId = insertGpuModel("NVIDIA A100 80GB", "80GB HBM2e", "https://vendor.example/a100");
        long offerId = insertOffer(platformId, gpuModelId, 8, CONFIG_8_CARDS,
                "https://platform-b.example/offers/a100x8", "https://platform-b.example/rent/a100x8",
                "CONFIRMED_AVAILABLE");
        // 原核验时间早于当前时刻 2 小时，到期时间在当前时刻之后。
        insertQuote(offerId, "https://platform-b.example/quotes/a100x8", "CNY", "PER_GPU_HOUR",
                new BigDecimal("12.50"), new BigDecimal("30.00"), new BigDecimal("8.0000"),
                new BigDecimal("5.00"), NOW.minus(Duration.ofHours(2)), NOW.plus(Duration.ofHours(22)));

        HttpResponse<String> response = get("/api/v1/offers/" + offerId);
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode data = dataOf(response);

        assertThat(data.path("offerId").asLong()).isEqualTo(offerId);
        assertThat(data.path("platformName").asText()).isEqualTo("平台乙");
        assertThat(data.path("gpuModel").asText()).isEqualTo("NVIDIA A100 80GB");
        assertThat(data.path("gpuCount").asInt()).isEqualTo(8);
        assertThat(data.path("configuration").asText()).isEqualTo(CONFIG_8_CARDS);
        // 方案来源链接来自数据库，不是拼装结果。
        assertThat(data.path("sourceUrl").asText())
                .isEqualTo("https://platform-b.example/offers/a100x8");
        assertThat(data.path("entryStatus").asText()).isEqualTo("CONFIRMED_AVAILABLE");
        // 仅已确认可用时返回官方租赁入口地址。
        assertThat(data.path("rentalEntryUrl").asText())
                .isEqualTo("https://platform-b.example/rent/a100x8");

        JsonNode quote = data.path("latestQuote");
        assertThat(quote.path("status").asText()).isEqualTo("VALID");
        // 原核验时间与到期时间按库内值返回。
        assertThat(quote.path("verifiedAt").asText()).isEqualTo("2026-12-11T22:00:00Z");
        assertThat(quote.path("expiresAt").asText()).isEqualTo("2026-12-12T22:00:00Z");
        assertThat(quote.path("sourceUrl").asText())
                .isEqualTo("https://platform-b.example/quotes/a100x8");
        assertThat(quote.path("currency").asText()).isEqualTo("CNY");
        assertThat(quote.path("billingMode").asText()).isEqualTo("PER_GPU_HOUR");
        assertThat(quote.path("unitPrice").decimalValue()).isEqualByComparingTo(new BigDecimal("12.50"));
        assertThat(quote.path("fixedFee").decimalValue()).isEqualByComparingTo(new BigDecimal("30.00"));
        assertThat(quote.path("billingQuantity").decimalValue()).isEqualByComparingTo(new BigDecimal("8.0000"));
        assertThat(quote.path("mandatoryFee").decimalValue()).isEqualByComparingTo(new BigDecimal("5.00"));
    }

    @Test
    void detailHidesRentalEntryAddressUntilConfirmedAvailable() throws Exception {
        long platformId = insertPlatform("平台丙", "https://platform-c.example", 24);
        long gpuModelId = insertGpuModel("NVIDIA H100 80GB", "80GB HBM3", "https://vendor.example/h100");
        long unconfirmed = insertOffer(platformId, gpuModelId, 8, CONFIG_8_CARDS,
                "https://platform-c.example/offers/unconfirmed", "https://platform-c.example/rent/unconfirmed",
                "UNCONFIRMED");
        long invalid = insertOffer(platformId, gpuModelId, 4, CONFIG_4_CARDS,
                "https://platform-c.example/offers/invalid", "https://platform-c.example/rent/invalid",
                "CONFIRMED_INVALID");

        JsonNode unconfirmedData = dataOf(get("/api/v1/offers/" + unconfirmed));
        assertThat(unconfirmedData.path("entryStatus").asText()).isEqualTo("UNCONFIRMED");
        // 尚未核对：只返回入口状态，不返回地址。
        assertThat(unconfirmedData.has("rentalEntryUrl")).isFalse();

        JsonNode invalidData = dataOf(get("/api/v1/offers/" + invalid));
        assertThat(invalidData.path("entryStatus").asText()).isEqualTo("CONFIRMED_INVALID");
        // 已确认失效：仍只返回入口状态，即使库里保留了原地址。
        assertThat(invalidData.has("rentalEntryUrl")).isFalse();
    }

    @Test
    void detailForOfferWithoutVerifiedQuoteShowsPendingAndNoPrice() throws Exception {
        long platformId = insertPlatform("平台丁", "https://platform-d.example", 24);
        long gpuModelId = insertGpuModel("NVIDIA A100 80GB", "80GB HBM2e", "https://vendor.example/a100");
        long offerId = insertOffer(platformId, gpuModelId, 8, CONFIG_8_CARDS,
                "https://platform-d.example/offers/a100x8", null, "UNCONFIRMED");

        JsonNode data = dataOf(get("/api/v1/offers/" + offerId));

        assertThat(data.path("sourceUrl").asText())
                .isEqualTo("https://platform-d.example/offers/a100x8");

        JsonNode quote = data.path("latestQuote");
        assertThat(quote.path("status").asText()).isEqualTo("PENDING_VERIFICATION");
        // 未成功核验：不返回任何价格与时间，也不伪造报价记录。
        assertThat(quote.has("verifiedAt")).isFalse();
        assertThat(quote.has("expiresAt")).isFalse();
        assertThat(quote.has("unitPrice")).isFalse();
        assertThat(quote.has("fixedFee")).isFalse();
        assertThat(quote.has("billingQuantity")).isFalse();
        assertThat(quote.has("mandatoryFee")).isFalse();
        assertThat(quote.has("currency")).isFalse();
        assertThat(quote.has("sourceUrl")).isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reference_quote WHERE offer_id = ?", Long.class, offerId)).isZero();
    }

    @Test
    void quoteExpiryUsesClockBoundary() throws Exception {
        long platformId = insertPlatform("平台戊", "https://platform-e.example", 24);
        long gpuModelId = insertGpuModel("NVIDIA A100 80GB", "80GB HBM2e", "https://vendor.example/a100");

        // 到期时间正好等于当前时刻：按边界判定为历史报价。
        long expiringNow = insertOffer(platformId, gpuModelId, 8, CONFIG_8_CARDS,
                "https://platform-e.example/offers/expiring-now", null, "UNCONFIRMED");
        insertQuote(expiringNow, "https://platform-e.example/quotes/expiring-now", "CNY", "PER_GPU_HOUR",
                new BigDecimal("12.50"), BigDecimal.ZERO, new BigDecimal("8.0000"), BigDecimal.ZERO,
                NOW.minus(Duration.ofHours(24)), NOW);

        // 差 1 秒到期：仍为有效报价。
        long stillValid = insertOffer(platformId, gpuModelId, 4, CONFIG_4_CARDS,
                "https://platform-e.example/offers/still-valid", null, "UNCONFIRMED");
        insertQuote(stillValid, "https://platform-e.example/quotes/still-valid", "CNY", "PER_GPU_HOUR",
                new BigDecimal("12.50"), BigDecimal.ZERO, new BigDecimal("4.0000"), BigDecimal.ZERO,
                NOW.minus(Duration.ofHours(24)).plusSeconds(1), NOW.plusSeconds(1));

        JsonNode expired = dataOf(get("/api/v1/offers/" + expiringNow)).path("latestQuote");
        assertThat(expired.path("status").asText()).isEqualTo("HISTORICAL");
        // 历史报价仍保留金额、来源链接与核验时间供查看。
        assertThat(expired.path("unitPrice").decimalValue()).isEqualByComparingTo(new BigDecimal("12.50"));
        assertThat(expired.path("sourceUrl").asText())
                .isEqualTo("https://platform-e.example/quotes/expiring-now");
        assertThat(expired.path("verifiedAt").asText()).isEqualTo("2026-12-11T00:00:00Z");

        JsonNode valid = dataOf(get("/api/v1/offers/" + stillValid)).path("latestQuote");
        assertThat(valid.path("status").asText()).isEqualTo("VALID");
    }

    @Test
    void detailOmitsBillingComponentsWithoutVerifiedValue() throws Exception {
        long platformId = insertPlatform("平台己", "https://platform-f.example", 24);
        long gpuModelId = insertGpuModel("NVIDIA A100 80GB", "80GB HBM2e", "https://vendor.example/a100");
        long offerId = insertOffer(platformId, gpuModelId, 8, CONFIG_8_CARDS,
                "https://platform-f.example/offers/partial", null, "UNCONFIRMED");
        insertQuoteWithUnknownComponents(offerId, "https://platform-f.example/quotes/partial",
                NOW.minus(Duration.ofHours(1)), NOW.plus(Duration.ofHours(23)));

        JsonNode quote = dataOf(get("/api/v1/offers/" + offerId)).path("latestQuote");

        assertThat(quote.path("status").asText()).isEqualTo("VALID");
        assertThat(quote.path("unitPrice").decimalValue()).isEqualByComparingTo(new BigDecimal("9.90"));
        // 计费明细的未知项保持缺失：没有可核验数值时不返回该字段。
        assertThat(quote.has("fixedFee")).isFalse();
        assertThat(quote.has("billingQuantity")).isFalse();
        assertThat(quote.has("mandatoryFee")).isFalse();
    }

    @Test
    void unknownOfferReturnsOfferNotFound() throws Exception {
        HttpResponse<String> response = get("/api/v1/offers/999999");
        assertThat(response.statusCode()).isEqualTo(404);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("OFFER_NOT_FOUND");
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();

        // 编号不是数字：属于输入非法，不是「不存在」。
        assertInvalidInput(get("/api/v1/offers/not-a-number"));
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

    private HttpResponse<String> get(String pathAndQuery) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url(pathAndQuery))).GET().build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String url(String pathAndQuery) {
        return "http://localhost:" + port + pathAndQuery;
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private long insertPlatform(String name, String sourceUrl, int quoteValidityHours) {
        jdbcTemplate.update("INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified) VALUES (?, ?, ?, TRUE)",
                name, sourceUrl, quoteValidityHours);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM platform WHERE source_url = ?", Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }

    private long insertGpuModel(String name, String parameters, String sourceUrl) {
        jdbcTemplate.update("INSERT INTO gpu_model (name, parameters, source_url) VALUES (?, ?, ?)",
                name, parameters, sourceUrl);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM gpu_model WHERE source_url = ?", Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }

    private long insertOffer(long platformId, long gpuModelId, int gpuCount, String configuration,
                             String sourceUrl, String rentalEntryUrl, String entryStatus) {
        jdbcTemplate.update("INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, "
                        + "source_url, rental_entry_url, entry_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                platformId, gpuModelId, gpuCount, configuration, sourceUrl, rentalEntryUrl, entryStatus);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM offer WHERE source_url = ?", Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }

    private void insertQuoteWithUnknownComponents(long offerId, String sourceUrl, Instant verifiedAt,
                                                  Instant expiresAt) {
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO reference_quote (offer_id, source_url, currency, billing_mode, unit_price, "
                            + "fixed_fee, billing_quantity, mandatory_fee, verified_at, expires_at) "
                            + "VALUES (?, ?, ?, ?, ?, NULL, NULL, NULL, ?, ?)");
            statement.setLong(1, offerId);
            statement.setString(2, sourceUrl);
            statement.setString(3, "CNY");
            statement.setString(4, "PER_GPU_HOUR");
            statement.setBigDecimal(5, new BigDecimal("9.90"));
            statement.setTimestamp(6, Timestamp.from(verifiedAt));
            statement.setTimestamp(7, Timestamp.from(expiresAt));
            return statement;
        });
    }

    private void insertQuote(long offerId, String sourceUrl, String currency, String billingMode,
                             BigDecimal unitPrice, BigDecimal fixedFee, BigDecimal billingQuantity,
                             BigDecimal mandatoryFee, Instant verifiedAt, Instant expiresAt) {
        jdbcTemplate.update("INSERT INTO reference_quote (offer_id, source_url, currency, billing_mode, "
                        + "unit_price, fixed_fee, billing_quantity, mandatory_fee, verified_at, expires_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                offerId, sourceUrl, currency, billingMode, unitPrice, fixedFee, billingQuantity,
                mandatoryFee, Timestamp.from(verifiedAt), Timestamp.from(expiresAt));
    }
}
