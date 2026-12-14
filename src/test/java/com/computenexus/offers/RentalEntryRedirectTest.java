package com.computenexus.offers;

import com.computenexus.common.ClockProvider;
import com.computenexus.service.FoundationSeedService;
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
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * 14 票验收：公开 GET /api/v1/offers/{id}/rental-entry 用 13 票保存并确认的官方租赁入口做跳转。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移。平台、GPU 型号、方案、入口状态与报价一律经
 * 03、04、06、07、13 票的真实管理接口建立；跳转请求按未登录用户发出，验证公开跳转权限。
 *
 * <p>HTTP 客户端显式关闭自动重定向（{@link HttpClient.Redirect#NEVER}），因此能直接看到
 * 302 状态码与 Location 头，而不是跟随后的第三方响应。
 *
 * <p>时钟为 08 票的 {@link MockBean} 可控时钟：把当前时刻推到报价到期之后即可得到历史报价，
 * 用于验证入口与报价状态相互独立。每次跳转前后对方案行与报价行做逐列快照比对，
 * 证明跳转是纯读取，不改变方案、入口状态与报价记录。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RentalEntryRedirectTest {

    /** 固定当前时刻：2026-12-12T00:00:00Z。历史报价用例在该时刻把报价推过到期边界。 */
    private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");

    /** 有效报价用例的核验时刻：距当前时刻 2 小时，默认 24 小时有效期内。 */
    private static final Instant VALID_VERIFIED_AT = NOW.minus(Duration.ofHours(2));

    /** 历史报价用例的核验时刻：距当前时刻 26 小时，默认 24 小时有效期已在 2 小时前到期。 */
    private static final Instant HISTORICAL_VERIFIED_AT = NOW.minus(Duration.ofHours(26));

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "rental-entry-" + UUID.randomUUID();

    private static final String OFFERS_PATH = "/api/v1/admin/offers";

    private static final String PLATFORMS_PATH = "/api/v1/admin/platforms";

    private static final String GPU_MODELS_PATH = "/api/v1/admin/gpu-models";

    private static final String PLATFORM_NAME = "青云 GPU 云";

    private static final String PLATFORM_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/";

    private static final String GPU_MODEL_NAME = "NVIDIA H100";

    private static final String GPU_MODEL_SOURCE = "https://www.nvidia.com/zh-cn/data-center/h100/";

    private static final String OFFER_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/h100-8/";

    /** 已确认可用的第三方官方租赁入口：跳转的 Location 应逐字符等于该地址。 */
    private static final String RENTAL_ENTRY = "https://console.qingcloud.com/gpu/rent/h100-8/";

    private static final String CONFIGURATION = "8 卡 H100，96 vCPU，1.5TB 内存，30TB NVMe";

    private static final String QUOTE_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/h100-8/#pricing";

    private static final String BILLING_MODE = "PER_GPU_HOUR";

    @LocalServerPort
    private int port;

    @Autowired
    private FoundationSeedService foundationSeedService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    /** 08 票的可控时钟：按用例把当前时刻钉在 NOW。 */
    @MockBean
    private ClockProvider clockProvider;

    /** 显式禁止自动跟随重定向：跳转验收必须看到 302 本身与 Location 头。 */
    private final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @BeforeEach
    void loadDemoSeed() {
        cleanTables();
        foundationSeedService.load(DEMO_PASSWORD);
    }

    @AfterEach
    void cleanTables() {
        // 共享 H2 内存库在测试类之间保留数据：按外键方向先清明细表。
        jdbcTemplate.update("DELETE FROM reference_quote");
        jdbcTemplate.update("DELETE FROM offer");
        jdbcTemplate.update("DELETE FROM gpu_model");
        jdbcTemplate.update("DELETE FROM platform");
        jdbcTemplate.update("DELETE FROM project");
        jdbcTemplate.update("DELETE FROM team_membership");
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
    }

    @Test
    void confirmedEntryRedirectsToSavedThirdPartyUrl() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createConfirmedOffer(adminSession);
        registerQuote(adminSession, offerId, VALID_VERIFIED_AT);
        when(clockProvider.now()).thenReturn(NOW);

        Map<String, Object> offerBefore = offerRow(offerId);
        QuoteRow quoteBefore = quoteRow(offerId);

        // 公开跳转不需要登录：已确认可用的入口返回 302 与保存的第三方地址。
        HttpResponse<String> response = get("/api/v1/offers/" + offerId + "/rental-entry", null);

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location"))
                .as("Location 必须是保存的官方租赁入口地址")
                .contains(RENTAL_ENTRY);
        // 跳转响应不是查询结果：没有 JSON 返回体，正文为空。
        assertThat(response.body()).as("302 跳转不应携带查询结果正文").isEmpty();

        // 跳转是纯读取：方案、入口状态与报价记录逐列保持原值。
        assertThat(offerRow(offerId)).isEqualTo(offerBefore);
        assertThat(quoteRow(offerId)).isEqualTo(quoteBefore);
        assertThat(quoteCount(offerId)).isEqualTo(1);

        // 公开详情不受跳转影响：入口仍开放，报价仍是有效报价。
        JsonNode detail = publicDetail(offerId);
        assertThat(detail.path("entryStatus").asText()).isEqualTo("CONFIRMED_AVAILABLE");
        assertThat(detail.path("rentalEntryUrl").asText()).isEqualTo(RENTAL_ENTRY);
        assertThat(detail.path("latestQuote").path("status").asText()).isEqualTo("VALID");
    }

    @Test
    void unconfirmedOrInvalidatedEntryReturnsEntryUnavailable() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, true);
        when(clockProvider.now()).thenReturn(NOW);

        // 新录入的入口尚未确认可用：返回入口暂不可用，且不发出任何第三方跳转。
        Map<String, Object> offerBefore = offerRow(offerId);
        HttpResponse<String> unconfirmed = get("/api/v1/offers/" + offerId + "/rental-entry", null);
        assertError(unconfirmed, 409, "ENTRY_UNAVAILABLE");
        assertThat(offerRow(offerId)).isEqualTo(offerBefore);

        // 确认可用后核实失效：同一入口再次请求仍返回入口暂不可用，原状态保留。
        confirmEntry(adminSession, offerId, "CONFIRMED_AVAILABLE");
        confirmEntry(adminSession, offerId, "CONFIRMED_INVALID");
        Map<String, Object> invalidated = offerRow(offerId);
        assertThat(invalidated.get("ENTRY_STATUS")).isEqualTo("CONFIRMED_INVALID");
        assertThat(invalidated.get("RENTAL_ENTRY_URL")).isEqualTo(RENTAL_ENTRY);

        HttpResponse<String> invalid = get("/api/v1/offers/" + offerId + "/rental-entry", null);
        assertError(invalid, 409, "ENTRY_UNAVAILABLE");
        // 失效入口的跳转请求同样不改变任何记录。
        assertThat(offerRow(offerId)).isEqualTo(invalidated);
    }

    @Test
    void historicalQuoteWithAvailableEntryStillRedirects() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createConfirmedOffer(adminSession);
        // 核验时刻早于当前时刻 26 小时：按默认 24 小时有效期，当前时刻已到期，成为历史报价。
        registerQuote(adminSession, offerId, HISTORICAL_VERIFIED_AT);
        when(clockProvider.now()).thenReturn(NOW);

        Map<String, Object> offerBefore = offerRow(offerId);
        QuoteRow quoteBefore = quoteRow(offerId);

        // 入口状态与报价状态分别判断：报价已历史而入口仍可用，跳转仍返回第三方地址。
        JsonNode detail = publicDetail(offerId);
        assertThat(detail.path("latestQuote").path("status").asText()).isEqualTo("HISTORICAL");
        assertThat(detail.path("entryStatus").asText()).isEqualTo("CONFIRMED_AVAILABLE");

        HttpResponse<String> response = get("/api/v1/offers/" + offerId + "/rental-entry", null);

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location")).contains(RENTAL_ENTRY);

        // 历史报价的跳转同样是纯读取：原金额、来源链接、核验时间与到期时间保持原值。
        assertThat(offerRow(offerId)).isEqualTo(offerBefore);
        assertThat(quoteRow(offerId)).isEqualTo(quoteBefore);
    }

    @Test
    void unknownOrInvalidOfferIdReturnsExpectedError() throws Exception {
        when(clockProvider.now()).thenReturn(NOW);

        assertError(get("/api/v1/offers/999999/rental-entry", null), 404, "OFFER_NOT_FOUND");
        assertError(get("/api/v1/offers/abc/rental-entry", null), 400, "INVALID_INPUT");
        assertError(get("/api/v1/offers/0/rental-entry", null), 400, "INVALID_INPUT");
    }

    // ---------- 数据准备：沿用 03/04/06/07/13 票的真实管理接口 ----------

    /** 建立方案并把入口确认为可用，返回方案编号。 */
    private long createConfirmedOffer(String sessionId) throws Exception {
        long offerId = createOffer(sessionId, true);
        confirmEntry(sessionId, offerId, "CONFIRMED_AVAILABLE");
        assertThat(offerRow(offerId).get("ENTRY_STATUS")).isEqualTo("CONFIRMED_AVAILABLE");
        return offerId;
    }

    private void confirmEntry(String sessionId, long offerId, String status) throws Exception {
        HttpResponse<String> response = put(entryStatusPath(offerId),
                entryPayload(status, RENTAL_ENTRY, OFFER_SOURCE), sessionId);
        assertThat(response.statusCode()).as("准备数据应能核对入口状态").isEqualTo(200);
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

    private long createOffer(String sessionId, boolean withEntryUrl) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("platformId", createPlatform(sessionId));
        body.put("gpuModelId", createGpuModel(sessionId));
        body.put("gpuCount", 8);
        body.put("configuration", CONFIGURATION);
        body.put("sourceUrl", OFFER_SOURCE);
        if (withEntryUrl) {
            body.put("rentalEntryUrl", RENTAL_ENTRY);
        }
        HttpResponse<String> response = post(OFFERS_PATH, body, sessionId);
        assertThat(response.statusCode()).as("准备数据应创建方案成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("offerId").asLong();
    }

    private Map<String, Object> entryPayload(String entryStatus, String rentalEntryUrl, String sourceUrl) {
        Map<String, Object> body = new HashMap<>();
        body.put("entryStatus", entryStatus);
        body.put("rentalEntryUrl", rentalEntryUrl);
        body.put("sourceUrl", sourceUrl);
        return body;
    }

    private String entryStatusPath(long offerId) {
        return OFFERS_PATH + "/" + offerId + "/entry-status";
    }

    /** 经 07 票管理接口登记一条通过核验的报价，使用默认 24 小时报价有效期。 */
    private void registerQuote(String sessionId, long offerId, Instant verifiedAt) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("sourceUrl", QUOTE_SOURCE);
        body.put("verifiedAt", verifiedAt.toString());
        body.put("currency", "CNY");
        body.put("billingMode", BILLING_MODE);
        body.put("unitPrice", new BigDecimal("21.50"));
        body.put("fixedFee", new BigDecimal("30.00"));
        body.put("billingQuantity", new BigDecimal("8"));
        body.put("mandatoryFee", new BigDecimal("5.00"));
        HttpResponse<String> response = post(OFFERS_PATH + "/" + offerId + "/quotes", body, sessionId);
        assertThat(response.statusCode()).as("准备数据应登记报价成功").isEqualTo(201);
    }

    // ---------- 行快照与读取辅助：与 13 票测试同口径 ----------

    private Map<String, Object> offerRow(long offerId) {
        return jdbcTemplate.queryForMap("""
                SELECT platform_id, gpu_model_id, gpu_count, configuration,
                       source_url, rental_entry_url, entry_status
                FROM offer WHERE id = ?
                """, offerId);
    }

    /**
     * 参考报价行的时效与金额快照：比较用 record 的逐列相等语义。
     */
    private record QuoteRow(Instant verifiedAt,
                            Instant expiresAt,
                            String sourceUrl,
                            String currency,
                            String billingMode,
                            BigDecimal unitPrice,
                            BigDecimal fixedFee,
                            BigDecimal billingQuantity,
                            BigDecimal mandatoryFee) {
    }

    private QuoteRow quoteRow(long offerId) {
        Map<String, Object> row = jdbcTemplate.queryForMap("""
                SELECT source_url, currency, billing_mode, unit_price, fixed_fee, billing_quantity
                       , mandatory_fee, verified_at, expires_at
                FROM reference_quote WHERE offer_id = ?
                """, offerId);
        return new QuoteRow(
                ((Timestamp) row.get("VERIFIED_AT")).toInstant(),
                ((Timestamp) row.get("EXPIRES_AT")).toInstant(),
                (String) row.get("SOURCE_URL"),
                (String) row.get("CURRENCY"),
                (String) row.get("BILLING_MODE"),
                (BigDecimal) row.get("UNIT_PRICE"),
                (BigDecimal) row.get("FIXED_FEE"),
                (BigDecimal) row.get("BILLING_QUANTITY"),
                (BigDecimal) row.get("MANDATORY_FEE"));
    }

    private long quoteCount(long offerId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reference_quote WHERE offer_id = ?", Long.class, offerId);
        return count == null ? 0L : count;
    }

    private JsonNode publicDetail(long offerId) throws Exception {
        HttpResponse<String> response = get("/api/v1/offers/" + offerId, null);
        assertThat(response.statusCode()).as("公开详情应可读取").isEqualTo(200);
        return objectMapper.readTree(response.body()).path("data");
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Object body, String sessionId) throws Exception {
        return send("POST", path, body, sessionId);
    }

    private HttpResponse<String> put(String path, Object body, String sessionId) throws Exception {
        return send("PUT", path, body, sessionId);
    }

    private HttpResponse<String> send(String method, String path, Object body, String sessionId)
            throws Exception {
        String payload = body == null ? "{}" : objectMapper.writeValueAsString(body);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(payload));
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

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
