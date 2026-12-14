package com.computenexus.offers;

import com.computenexus.common.ClockProvider;
import com.computenexus.service.FoundationSeedService;
import com.computenexus.service.QuoteCollectionResult;
import com.computenexus.service.QuoteCollectionService;
import com.computenexus.service.QuoteCollectionTarget;
import com.computenexus.service.ThirdPlatformCollector;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * 12 票验收：一次采集失败不写入报价、不刷新核验时间与到期时间，失败原因落库可查。
 *
 * <p>第三方平台接入保持抽象：测试用本地失败测试替身实现 {@link ThirdPlatformCollector}，
 * 模拟适配器读取官方来源失败抛出异常；采集本身不选平台、不发外网请求。
 *
 * <p>三种场景沿用 2-8 的读取时状态判断（核验时间、到期时间与当前时间比较）：
 * 原有效报价保持有效、已到期报价仍为历史报价、无原报价保持待核验报价。
 *
 * <p>核对分三层，不互相推断：库内报价与采集记录用独立 SQL 回查；公开详情
 * {@code GET /api/v1/offers/{编号}} 与管理员采集记录 {@code GET /api/v1/admin/collection-runs}
 * 用真实 HTTP 请求核对。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class QuoteCollectionFailureTest {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "quote-collection-failure-" + UUID.randomUUID();

    private static final String PLATFORMS_PATH = "/api/v1/admin/platforms";

    private static final String OFFERS_PATH = "/api/v1/admin/offers";

    private static final String GPU_MODELS_PATH = "/api/v1/admin/gpu-models";

    private static final String COLLECTION_RUNS_PATH = "/api/v1/admin/collection-runs";

    private static final String PLATFORM_NAME = "青云 GPU 云";

    private static final String PLATFORM_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/";

    private static final String GPU_MODEL_NAME = "NVIDIA H100";

    private static final String GPU_MODEL_SOURCE = "https://www.nvidia.com/zh-cn/data-center/h100/";

    private static final String OFFER_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/h100-8/";

    private static final String CONFIGURATION = "8 卡 H100，96 vCPU，1.5TB 内存，30TB NVMe";

    /** 原报价来源链接：第三方平台的公开计费页面。 */
    private static final String QUOTE_SOURCE = "https://www.qingcloud.com/pricing/gpu/h100-8/";

    private static final String CURRENCY = "CNY";

    private static final String BILLING_MODE = "按卡每小时";

    /** 原报价的真实核验时间取固定时刻，使到期时间可独立算出（默认有效期 24 小时）。 */
    private static final Instant VERIFIED_AT = Instant.parse("2026-12-12T04:00:00Z");

    private static final Instant EXPIRES_AT = VERIFIED_AT.plus(24, ChronoUnit.HOURS);

    /** 成功采集登记原报价时的记录时间。 */
    private static final Instant SUCCESS_RECORDED_AT = Instant.parse("2026-12-12T09:00:00Z");

    /** 失败采集发生的时间：早于到期时间，读取时原报价仍有效。 */
    private static final Instant FAILED_RECORDED_AT = Instant.parse("2026-12-12T10:00:00Z");

    /** 失败采集发生的时间：晚于到期时间，读取时原报价已进入历史报价。 */
    private static final Instant FAILED_AFTER_EXPIRY_AT = VERIFIED_AT.plus(25, ChronoUnit.HOURS);

    /** 失败测试替身抛出的原因，应原样落库并经管理员查询返回。 */
    private static final String FAILURE_MESSAGE = "第三方平台采集接口暂不可用";

    private static final BigDecimal UNIT_PRICE = new BigDecimal("9.90");

    @LocalServerPort
    private int port;

    @Autowired
    private FoundationSeedService foundationSeedService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private QuoteCollectionService quoteCollectionService;

    @MockBean
    private ClockProvider clockProvider;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeEach
    void loadDemoSeed() {
        cleanTables();
        foundationSeedService.load(DEMO_PASSWORD);
    }

    @AfterEach
    void cleanTables() {
        // 共享 H2 内存库在测试类之间保留数据：按外键方向先清明细表。
        jdbcTemplate.update("DELETE FROM collection_run");
        jdbcTemplate.update("DELETE FROM reference_quote");
        jdbcTemplate.update("DELETE FROM offer");
        jdbcTemplate.update("DELETE FROM gpu_model");
        jdbcTemplate.update("DELETE FROM platform");
        jdbcTemplate.update("DELETE FROM project");
        jdbcTemplate.update("DELETE FROM team_membership");
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
    }

    /**
     * 失败测试替身：模拟第三方平台接入适配器读取官方来源失败，抛出携带原因的异常。
     */
    private static class FailingCollector implements ThirdPlatformCollector {

        private final String failureMessage;

        private FailingCollector(String failureMessage) {
            this.failureMessage = failureMessage;
        }

        @Override
        public QuoteCollectionResult collect(QuoteCollectionTarget target) {
            throw new IllegalStateException(failureMessage);
        }
    }

    @Test
    void failedCollectionKeepsValidQuoteAndOriginalValues() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession);
        registerOriginalQuote(offerId);

        // 下一次采集失败：失败时间早于到期时间，读取时原报价仍有效。
        when(clockProvider.now()).thenReturn(FAILED_RECORDED_AT);
        FailingCollector collector = new FailingCollector(FAILURE_MESSAGE);
        assertThatThrownBy(() -> quoteCollectionService.collect(collector, offerId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FAILURE_MESSAGE);

        // 库内核对：失败尝试不新增报价，原报价条数、金额、来源、核验时间和到期时间均未变化。
        assertThat(quoteCount()).isEqualTo(1);
        Map<String, Object> quoteRow = jdbcTemplate.queryForMap(
                "SELECT offer_id, source_url, currency, billing_mode, unit_price, verified_at, expires_at "
                        + "FROM reference_quote WHERE offer_id = ?", offerId);
        assertThat(((Number) quoteRow.get("OFFER_ID")).longValue()).isEqualTo(offerId);
        assertThat(quoteRow.get("SOURCE_URL")).isEqualTo(QUOTE_SOURCE);
        assertThat(quoteRow.get("CURRENCY")).isEqualTo(CURRENCY);
        assertThat(quoteRow.get("BILLING_MODE")).isEqualTo(BILLING_MODE);
        assertThat((BigDecimal) quoteRow.get("UNIT_PRICE")).isEqualByComparingTo("9.90");
        assertThat(((Timestamp) quoteRow.get("VERIFIED_AT")).toInstant()).isEqualTo(VERIFIED_AT);
        assertThat(((Timestamp) quoteRow.get("EXPIRES_AT")).toInstant()).isEqualTo(EXPIRES_AT);

        // 库内核对：失败采集记录状态 FAILED，原因落库，指向平台与目标方案，记录时间取时钟替身固定值。
        Map<String, Object> failedRow = jdbcTemplate.queryForMap(
                "SELECT platform_id, recorded_at, status, reason, offer_id FROM collection_run "
                        + "WHERE status = 'FAILED'");
        assertThat(((Number) failedRow.get("PLATFORM_ID")).longValue()).isEqualTo(platformIdOf(PLATFORM_SOURCE));
        assertThat(((Timestamp) failedRow.get("RECORDED_AT")).toInstant()).isEqualTo(FAILED_RECORDED_AT);
        assertThat(failedRow.get("REASON")).isEqualTo(FAILURE_MESSAGE);
        assertThat(((Number) failedRow.get("OFFER_ID")).longValue()).isEqualTo(offerId);

        // 公开详情：一次请求仍返回原报价及原核验时间，状态为有效报价。
        JsonNode quote = getOfferDetailLatestQuote(offerId);
        assertThat(quote.path("status").asText()).isEqualTo("VALID");
        assertThat(quote.path("unitPrice").decimalValue()).isEqualByComparingTo("9.90");
        assertThat(quote.path("sourceUrl").asText()).isEqualTo(QUOTE_SOURCE);
        assertThat(quote.path("verifiedAt").asText()).isEqualTo(VERIFIED_AT.toString());
        assertThat(quote.path("expiresAt").asText()).isEqualTo(EXPIRES_AT.toString());

        // 管理员 HTTP 查询：失败记录及原因可查，此前的成功记录保持原样。
        JsonNode page = dataOf(adminSession, COLLECTION_RUNS_PATH);
        assertThat(page.path("totalItems").asLong()).isEqualTo(2);
        JsonNode failedItem = page.path("items").get(0);
        assertThat(failedItem.path("status").asText()).isEqualTo("FAILED");
        assertThat(failedItem.path("reason").asText()).isEqualTo(FAILURE_MESSAGE);
        assertThat(failedItem.path("platformName").asText()).isEqualTo(PLATFORM_NAME);
        assertThat(failedItem.path("recordedAt").asText()).isEqualTo(FAILED_RECORDED_AT.toString());
        assertThat(failedItem.path("offerId").asLong()).isEqualTo(offerId);
        JsonNode successItem = page.path("items").get(1);
        assertThat(successItem.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(successItem.path("reason").isMissingNode()).isTrue();
    }

    @Test
    void failedCollectionKeepsExpiredQuoteHistorical() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession);
        registerOriginalQuote(offerId);

        // 下一次采集失败：失败时间已过原报价的到期时刻，读取时按 2-8 的口径展示历史报价。
        when(clockProvider.now()).thenReturn(FAILED_AFTER_EXPIRY_AT);
        FailingCollector collector = new FailingCollector(FAILURE_MESSAGE);
        assertThatThrownBy(() -> quoteCollectionService.collect(collector, offerId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FAILURE_MESSAGE);

        // 库内核对：原报价及其核验时间、到期时间保持原值，失败尝试不刷新任何字段。
        assertThat(quoteCount()).isEqualTo(1);
        Map<String, Object> quoteRow = jdbcTemplate.queryForMap(
                "SELECT unit_price, source_url, verified_at, expires_at FROM reference_quote WHERE offer_id = ?",
                offerId);
        assertThat((BigDecimal) quoteRow.get("UNIT_PRICE")).isEqualByComparingTo("9.90");
        assertThat(quoteRow.get("SOURCE_URL")).isEqualTo(QUOTE_SOURCE);
        assertThat(((Timestamp) quoteRow.get("VERIFIED_AT")).toInstant()).isEqualTo(VERIFIED_AT);
        assertThat(((Timestamp) quoteRow.get("EXPIRES_AT")).toInstant()).isEqualTo(EXPIRES_AT);

        // 库内核对：失败采集记录可查，指向原方案。
        Map<String, Object> failedRow = jdbcTemplate.queryForMap(
                "SELECT recorded_at, status, reason, offer_id FROM collection_run WHERE status = 'FAILED'");
        assertThat(((Timestamp) failedRow.get("RECORDED_AT")).toInstant()).isEqualTo(FAILED_AFTER_EXPIRY_AT);
        assertThat(failedRow.get("REASON")).isEqualTo(FAILURE_MESSAGE);
        assertThat(((Number) failedRow.get("OFFER_ID")).longValue()).isEqualTo(offerId);

        // 公开详情：仍显示历史报价，金额、来源与核验时间为原值。
        JsonNode quote = getOfferDetailLatestQuote(offerId);
        assertThat(quote.path("status").asText()).isEqualTo("HISTORICAL");
        assertThat(quote.path("unitPrice").decimalValue()).isEqualByComparingTo("9.90");
        assertThat(quote.path("sourceUrl").asText()).isEqualTo(QUOTE_SOURCE);
        assertThat(quote.path("verifiedAt").asText()).isEqualTo(VERIFIED_AT.toString());
        assertThat(quote.path("expiresAt").asText()).isEqualTo(EXPIRES_AT.toString());

        // 管理员 HTTP 查询：失败记录及原因可查。
        JsonNode page = dataOf(adminSession, COLLECTION_RUNS_PATH);
        assertThat(page.path("totalItems").asLong()).isEqualTo(2);
        assertThat(page.path("items").get(0).path("status").asText()).isEqualTo("FAILED");
        assertThat(page.path("items").get(0).path("reason").asText()).isEqualTo(FAILURE_MESSAGE);
        assertThat(page.path("items").get(0).path("offerId").asLong()).isEqualTo(offerId);
    }

    @Test
    void failedCollectionLeavesOfferPendingVerification() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession);
        when(clockProvider.now()).thenReturn(FAILED_RECORDED_AT);

        // 没有已有报价时采集失败：不写入任何报价。
        FailingCollector collector = new FailingCollector(FAILURE_MESSAGE);
        assertThatThrownBy(() -> quoteCollectionService.collect(collector, offerId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FAILURE_MESSAGE);

        // 库内核对：无报价记录；失败采集记录指向方案与平台，原因落库。
        assertThat(quoteCount()).isZero();
        Map<String, Object> failedRow = jdbcTemplate.queryForMap(
                "SELECT platform_id, recorded_at, status, reason, offer_id FROM collection_run "
                        + "WHERE status = 'FAILED'");
        assertThat(((Number) failedRow.get("PLATFORM_ID")).longValue()).isEqualTo(platformIdOf(PLATFORM_SOURCE));
        assertThat(((Timestamp) failedRow.get("RECORDED_AT")).toInstant()).isEqualTo(FAILED_RECORDED_AT);
        assertThat(failedRow.get("REASON")).isEqualTo(FAILURE_MESSAGE);
        assertThat(((Number) failedRow.get("OFFER_ID")).longValue()).isEqualTo(offerId);

        // 公开详情：仍显示待核验报价，不展示价格、核验时间与来源链接。
        JsonNode quote = getOfferDetailLatestQuote(offerId);
        assertThat(quote.path("status").asText()).isEqualTo("PENDING_VERIFICATION");
        assertThat(quote.path("unitPrice").isMissingNode()).isTrue();
        assertThat(quote.path("verifiedAt").isMissingNode()).isTrue();
        assertThat(quote.path("sourceUrl").isMissingNode()).isTrue();

        // 管理员 HTTP 查询：失败记录及原因可查。
        JsonNode page = dataOf(adminSession, COLLECTION_RUNS_PATH);
        assertThat(page.path("totalItems").asLong()).isEqualTo(1);
        assertThat(page.path("items").get(0).path("status").asText()).isEqualTo("FAILED");
        assertThat(page.path("items").get(0).path("reason").asText()).isEqualTo(FAILURE_MESSAGE);
        assertThat(page.path("items").get(0).path("offerId").asLong()).isEqualTo(offerId);
    }

    @Test
    void failedReasonIsTruncatedToCollectionRunColumnWidth() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession);
        when(clockProvider.now()).thenReturn(FAILED_RECORDED_AT);

        // 超长失败原因：截断到采集记录原因列宽（500 字符）后落库，保证失败记录不因超长而丢失。
        String longMessage = "平台返回异常：" + "x".repeat(600);
        assertThatThrownBy(() -> quoteCollectionService.collect(new FailingCollector(longMessage), offerId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(longMessage);

        String reason = jdbcTemplate.queryForObject(
                "SELECT reason FROM collection_run WHERE status = 'FAILED'", String.class);
        assertThat(reason).hasSize(500).startsWith("平台返回异常：").endsWith("x");
    }

    /**
     * 预置原报价：走 11 票的采集登记路径，一次成功采集在默认 24 小时有效期下登记原报价。
     */
    private void registerOriginalQuote(long offerId) {
        when(clockProvider.now()).thenReturn(SUCCESS_RECORDED_AT);
        StubCollector collector = new StubCollector();
        collector.nextResult = new QuoteCollectionResult(offerId, QUOTE_SOURCE, VERIFIED_AT, CURRENCY,
                BILLING_MODE, UNIT_PRICE, new BigDecimal("120.00"), new BigDecimal("8"), new BigDecimal("30.00"));
        quoteCollectionService.collect(collector, offerId);
        assertThat(quoteCount()).isEqualTo(1);
    }

    /**
     * 成功登记用测试替身：返回准备好的采集结果（仅用于预置原报价）。
     */
    private static class StubCollector implements ThirdPlatformCollector {

        private QuoteCollectionResult nextResult;

        @Override
        public QuoteCollectionResult collect(QuoteCollectionTarget target) {
            return nextResult;
        }
    }

    private JsonNode getOfferDetailLatestQuote(long offerId) throws Exception {
        return dataOf(null, "/api/v1/offers/" + offerId).path("latestQuote");
    }

    private long quoteCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reference_quote", Long.class);
        return count == null ? 0L : count;
    }

    private long platformIdOf(String sourceUrl) {
        return jdbcTemplate.queryForObject("SELECT id FROM platform WHERE source_url = ?", Long.class, sourceUrl);
    }

    private JsonNode dataOf(String sessionId, String pathAndQuery) throws Exception {
        HttpResponse<String> response = get(pathAndQuery, sessionId);
        assertThat(response.statusCode()).as("GET %s", pathAndQuery).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        return body.path("data");
    }

    private long createOffer(String sessionId) throws Exception {
        long platformId = createPlatform(sessionId);
        long gpuModelId = createGpuModel(sessionId);
        Map<String, Object> body = new HashMap<>();
        body.put("platformId", platformId);
        body.put("gpuModelId", gpuModelId);
        body.put("gpuCount", 8);
        body.put("configuration", CONFIGURATION);
        body.put("sourceUrl", OFFER_SOURCE);
        HttpResponse<String> response = post(OFFERS_PATH, body, sessionId);
        assertThat(response.statusCode()).as("准备数据应创建方案成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("offerId").asLong();
    }

    private long createPlatform(String sessionId) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", PLATFORM_NAME);
        body.put("mainlandChinaVerified", true);
        body.put("sourceUrl", PLATFORM_SOURCE);
        HttpResponse<String> response = post(PLATFORMS_PATH, body, sessionId);
        assertThat(response.statusCode()).as("准备数据应登记平台成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("platformId").asLong();
    }

    private long createGpuModel(String sessionId) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", GPU_MODEL_NAME);
        body.put("parameters", "显存 80GB HBM3；FP16 989 TFLOPS；功耗 700W");
        body.put("sourceUrl", GPU_MODEL_SOURCE);
        HttpResponse<String> response = post(GPU_MODELS_PATH, body, sessionId);
        assertThat(response.statusCode()).as("准备数据应维护 GPU 型号成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("gpuModelId").asLong();
    }

    private HttpResponse<String> get(String pathAndQuery, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(pathAndQuery))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Object body, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String login(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", DEMO_PASSWORD));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/login")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("种子账号应能实际登录").isEqualTo(200);
        String sessionId = extractSessionId(response);
        assertThat(sessionId).isNotBlank();
        return sessionId;
    }

    private String extractSessionId(HttpResponse<String> response) {
        for (String cookie : response.headers().allValues("set-cookie")) {
            if (cookie.startsWith("JSESSIONID=")) {
                String value = cookie.substring("JSESSIONID=".length());
                int separator = value.indexOf(';');
                return separator < 0 ? value : value.substring(0, separator);
            }
        }
        return null;
    }

    private String url(String pathAndQuery) {
        return "http://localhost:" + port + pathAndQuery;
    }
}
