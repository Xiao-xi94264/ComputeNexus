package com.computenexus.offers;

import com.computenexus.service.FoundationSeedService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

/**
 * 09 票验收：管理员按平台配置报价有效期。
 *
 * <p>接缝是两个 HTTP 接口：{@code PUT /api/v1/admin/platforms/{id}/quote-window} 更新平台有效期，
 * {@code GET /api/v1/offers/{id}/quotes}（08 票的报价历史查询）核对生效范围。库内结果用独立 SQL
 * 回查，不从接口响应推断。第三方平台、GPU 型号、方案与报价经 03、04、06、07 票的真实管理接口建立，
 * 身份来自 foundation/06 的真实种子与真实登录会话。
 *
 * <p>验收口径（规格第 2.2、4、5 节）：更新成功返回 200 与新有效期及生效范围；非法输入返回
 * {@code 400 INVALID_INPUT}，平台不存在返回 {@code 404 PLATFORM_NOT_FOUND}；有效期调整只用于
 * 随后登记的报价——已登记报价的核验时间与到期时间保持原值，新报价按新有效期从其核验时间起算。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlatformQuoteWindowTest {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "platform-quote-window-" + UUID.randomUUID();

    private static final String PLATFORMS_PATH = "/api/v1/admin/platforms";

    private static final String OFFERS_PATH = "/api/v1/admin/offers";

    private static final String GPU_MODELS_PATH = "/api/v1/admin/gpu-models";

    private static final String PLATFORM_NAME = "青云 GPU 云";

    private static final String PLATFORM_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/";

    private static final String GPU_MODEL_NAME = "NVIDIA H100";

    private static final String GPU_MODEL_SOURCE = "https://www.nvidia.com/zh-cn/data-center/h100/";

    private static final String OFFER_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/h100-8/";

    private static final String RENTAL_ENTRY = "https://console.qingcloud.com/gpu/rent/h100-8/";

    private static final String CONFIGURATION = "8 卡 H100，96 vCPU，1.5TB 内存，30TB NVMe";

    private static final String QUOTE_SOURCE = "https://www.qingcloud.com/pricing/gpu/h100-8/";

    private static final String CURRENCY = "CNY";

    private static final String BILLING_MODE = "按卡每小时";

    private static final BigDecimal UNIT_PRICE = new BigDecimal("9.90");

    /** 旧报价的真实核验时间取固定时刻，使两条报价的到期时间都可独立算出。 */
    private static final Instant OLD_VERIFIED_AT = Instant.parse("2026-12-12T04:00:00Z");

    /** 登记平台时显式给出的旧有效期（小时）。 */
    private static final int OLD_VALIDITY_HOURS = 24;

    /** 票面验收使用的新有效期（小时）。 */
    private static final int NEW_VALIDITY_HOURS = 48;

    @LocalServerPort
    private int port;

    @Autowired
    private FoundationSeedService foundationSeedService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeEach
    void loadDemoSeed() {
        cleanTables();
        foundationSeedService.load(DEMO_PASSWORD);
    }

    @AfterEach
    void cleanTables() {
        // 共享 H2 内存库在测试类之间保留数据：按外键方向先清明细表，再清平台与地基表。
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
    void updatedValidityAppliesOnlyToQuotesRegisteredAfterwards() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession, OLD_VALIDITY_HOURS);
        long offerId = createOffer(adminSession, platformId, createGpuModel(adminSession));
        registerQuote(adminSession, offerId, OLD_VERIFIED_AT);

        // 用 HTTP 登记一条旧报价后调整平台有效期：成功返回 200、新有效期和生效范围。
        HttpResponse<String> updateResponse = put(quoteWindowPath(platformId),
                Map.of("quoteValidityHours", NEW_VALIDITY_HOURS), adminSession);

        assertThat(updateResponse.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(updateResponse.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        JsonNode data = body.path("data");
        assertThat(data.path("platformId").asLong()).isEqualTo(platformId);
        assertThat(data.path("quoteValidityHours").asInt()).isEqualTo(NEW_VALIDITY_HOURS);
        // 生效范围按规格第 2.2 节：仅用于随后登记的报价。
        assertThat(data.path("appliesTo").asText()).isEqualTo("SUBSEQUENT_QUOTES");

        // 库内回查：平台行本身已更新。
        Map<String, Object> storedPlatform = storedPlatform(platformId);
        assertThat(storedPlatform.get("quote_validity_hours")).isEqualTo(NEW_VALIDITY_HOURS);

        // 再登记一条核验时间更晚的报价：登记响应的到期时间按新有效期从其核验时间起算。
        Instant newVerifiedAt = OLD_VERIFIED_AT.plus(1, ChronoUnit.HOURS);
        long newQuoteId = registerQuote(adminSession, offerId, newVerifiedAt);

        // 通过 08 票的历史查询核对：新报价按新有效期计算，旧报价的核验时间与到期时间保持原值。
        JsonNode items = getData("/api/v1/offers/" + offerId + "/quotes").path("items");
        assertThat(items).hasSize(2);
        JsonNode newer = items.get(0);
        assertThat(Instant.parse(newer.path("verifiedAt").asText())).isEqualTo(newVerifiedAt);
        assertThat(Instant.parse(newer.path("expiresAt").asText()))
                .isEqualTo(newVerifiedAt.plus(NEW_VALIDITY_HOURS, ChronoUnit.HOURS));
        JsonNode older = items.get(1);
        assertThat(Instant.parse(older.path("verifiedAt").asText())).isEqualTo(OLD_VERIFIED_AT);
        assertThat(Instant.parse(older.path("expiresAt").asText()))
                .isEqualTo(OLD_VERIFIED_AT.plus(OLD_VALIDITY_HOURS, ChronoUnit.HOURS));

        // 独立 SQL 回查：旧报价行的核验时间与到期时间保持登记时的原值。
        Map<String, Object> oldRow = quoteRowByOfferIdAndVerifiedAt(offerId, OLD_VERIFIED_AT);
        assertThat(((Timestamp) oldRow.get("VERIFIED_AT")).toInstant()).isEqualTo(OLD_VERIFIED_AT);
        assertThat(((Timestamp) oldRow.get("EXPIRES_AT")).toInstant())
                .isEqualTo(OLD_VERIFIED_AT.plus(OLD_VALIDITY_HOURS, ChronoUnit.HOURS));
        assertThat(((Timestamp) quoteRow(newQuoteId).get("EXPIRES_AT")).toInstant())
                .isEqualTo(newVerifiedAt.plus(NEW_VALIDITY_HOURS, ChronoUnit.HOURS));
    }

    @Test
    void quoteWindowUpdateRequiresAdmin() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession, OLD_VALIDITY_HOURS);

        // 未登录：即使请求体合法也先按未登录拒绝。
        assertAuthRequired(put(quoteWindowPath(platformId),
                Map.of("quoteValidityHours", NEW_VALIDITY_HOURS), null));

        // 普通成员与团队负责人：登录成功但没有管理员权限。
        assertForbidden(put(quoteWindowPath(platformId),
                Map.of("quoteValidityHours", NEW_VALIDITY_HOURS),
                login(FoundationSeedService.DEMO_MEMBER_USERNAME)));
        assertForbidden(put(quoteWindowPath(platformId),
                Map.of("quoteValidityHours", NEW_VALIDITY_HOURS),
                login(FoundationSeedService.DEMO_OWNER_USERNAME)));

        // 门禁先于写入：平台行的有效期保持登记时的原值。
        assertThat(storedPlatform(platformId).get("quote_validity_hours")).isEqualTo(OLD_VALIDITY_HOURS);
    }

    @Test
    void invalidQuoteWindowInputIsRejectedWithoutWriting() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession, OLD_VALIDITY_HOURS);

        // 请求体缺失或报价有效期缺失：更新接口的报价有效期是必填入参（规格第 4 节）。
        assertInvalidInput(put(quoteWindowPath(platformId), null, adminSession));
        assertInvalidInput(put(quoteWindowPath(platformId), Map.of(), adminSession));

        // 报价有效期必须是正整数小时，与登记口径一致。
        assertInvalidInput(put(quoteWindowPath(platformId),
                Map.of("quoteValidityHours", 0), adminSession));
        assertInvalidInput(put(quoteWindowPath(platformId),
                Map.of("quoteValidityHours", -1), adminSession));

        // 路径编号非法：非数字、0、负数都按入参问题拒绝。
        assertInvalidInput(put(PLATFORMS_PATH + "/abc/quote-window",
                Map.of("quoteValidityHours", NEW_VALIDITY_HOURS), adminSession));
        assertInvalidInput(put(PLATFORMS_PATH + "/0/quote-window",
                Map.of("quoteValidityHours", NEW_VALIDITY_HOURS), adminSession));
        assertInvalidInput(put(PLATFORMS_PATH + "/-1/quote-window",
                Map.of("quoteValidityHours", NEW_VALIDITY_HOURS), adminSession));

        // 全部拒绝：平台行的有效期保持登记时的原值。
        assertThat(storedPlatform(platformId).get("quote_validity_hours")).isEqualTo(OLD_VALIDITY_HOURS);
    }

    @Test
    void unknownPlatformReturnsPlatformNotFound() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession, OLD_VALIDITY_HOURS);

        assertError(put(PLATFORMS_PATH + "/999999/quote-window",
                Map.of("quoteValidityHours", NEW_VALIDITY_HOURS), adminSession),
                404, "PLATFORM_NOT_FOUND");

        // 存在的平台不受影响。
        assertThat(storedPlatform(platformId).get("quote_validity_hours")).isEqualTo(OLD_VALIDITY_HOURS);
    }

    private String quoteWindowPath(long platformId) {
        return PLATFORMS_PATH + "/" + platformId + "/quote-window";
    }

    private long registerQuote(String sessionId, long offerId, Instant verifiedAt) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("sourceUrl", QUOTE_SOURCE);
        body.put("currency", CURRENCY);
        body.put("verifiedAt", verifiedAt.toString());
        body.put("billingMode", BILLING_MODE);
        body.put("unitPrice", UNIT_PRICE);
        HttpResponse<String> response = post(OFFERS_PATH + "/" + offerId + "/quotes", body, sessionId);
        assertThat(response.statusCode()).as("准备数据应登记报价成功").isEqualTo(201);
        JsonNode data = objectMapper.readTree(response.body()).path("data");
        assertThat(Instant.parse(data.path("verifiedAt").asText())).isEqualTo(verifiedAt);
        return data.path("quoteId").asLong();
    }

    private long createPlatform(String sessionId, int quoteValidityHours) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", PLATFORM_NAME);
        body.put("sourceUrl", PLATFORM_SOURCE);
        body.put("quoteValidityHours", quoteValidityHours);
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

    private long createOffer(String sessionId, long platformId, long gpuModelId) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("platformId", platformId);
        body.put("gpuModelId", gpuModelId);
        body.put("gpuCount", 8);
        body.put("configuration", CONFIGURATION);
        body.put("sourceUrl", OFFER_SOURCE);
        body.put("rentalEntryUrl", RENTAL_ENTRY);
        HttpResponse<String> response = post(OFFERS_PATH, body, sessionId);
        assertThat(response.statusCode()).as("准备数据应创建方案成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("offerId").asLong();
    }

    private Map<String, Object> storedPlatform(long platformId) {
        return jdbcTemplate.queryForMap(
                "SELECT name, source_url, quote_validity_hours FROM platform WHERE id = ?", platformId);
    }

    private Map<String, Object> quoteRow(long quoteId) {
        return jdbcTemplate.queryForMap(
                "SELECT offer_id, verified_at, expires_at FROM reference_quote WHERE id = ?", quoteId);
    }

    private Map<String, Object> quoteRowByOfferIdAndVerifiedAt(long offerId, Instant verifiedAt) {
        return jdbcTemplate.queryForMap("""
                SELECT verified_at, expires_at FROM reference_quote
                WHERE offer_id = ? AND verified_at = ?
                """, offerId, Timestamp.from(verifiedAt));
    }

    private JsonNode getData(String path) throws Exception {
        HttpResponse<String> response = get(path, null);
        assertThat(response.statusCode()).as("GET %s", path).isEqualTo(200);
        return objectMapper.readTree(response.body()).path("data");
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void assertAuthRequired(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(401);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("AUTH_REQUIRED");
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private void assertForbidden(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(403);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("FORBIDDEN");
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private void assertInvalidInput(HttpResponse<String> response) throws Exception {
        assertError(response, 400, "INVALID_INPUT");
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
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

    private HttpResponse<String> put(String path, Object body, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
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
