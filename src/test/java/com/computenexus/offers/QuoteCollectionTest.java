package com.computenexus.offers;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.ClockProvider;
import com.computenexus.service.FoundationSeedService;
import com.computenexus.service.QuoteCollectionOutcome;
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
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
 * 11 票验收：自动采集接口登记成功结果，管理员经采集记录查询核对来源与结果。
 *
 * <p>第三方平台接入保持抽象：测试用本地测试替身实现 {@link ThirdPlatformCollector}，模拟一次
 * 自动采集返回的来源链接、真实核验时间、计费明细与关联方案；采集本身不选平台、不发外网请求。
 * 采集走 2-7 的统一报价登记（含去重与 2-9 的平台有效期），成功后保存采集记录。
 *
 * <p>核对分两层：库内结果用独立 SQL 回查，接口结果用真实登录的管理员会话请求
 * {@code GET /api/v1/admin/collection-runs} 与公开报价查询，不互相推断。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class QuoteCollectionTest {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "quote-collection-" + UUID.randomUUID();

    private static final String PLATFORMS_PATH = "/api/v1/admin/platforms";

    private static final String OFFERS_PATH = "/api/v1/admin/offers";

    private static final String GPU_MODELS_PATH = "/api/v1/admin/gpu-models";

    private static final String COLLECTION_RUNS_PATH = "/api/v1/admin/collection-runs";

    private static final String PLATFORM_NAME = "青云 GPU 云";

    private static final String PLATFORM_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/";

    private static final String OTHER_PLATFORM_NAME = "星河算力";

    private static final String OTHER_PLATFORM_SOURCE = "https://www.xinghe-compute.cn/gpu/";

    private static final String GPU_MODEL_NAME = "NVIDIA H100";

    private static final String GPU_MODEL_SOURCE = "https://www.nvidia.com/zh-cn/data-center/h100/";

    private static final String OFFER_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/h100-8/";

    private static final String CONFIGURATION = "8 卡 H100，96 vCPU，1.5TB 内存，30TB NVMe";

    /** 采集结果携带的报价来源链接：第三方平台的公开计费页面。 */
    private static final String QUOTE_SOURCE = "https://www.qingcloud.com/pricing/gpu/h100-8/";

    private static final String CURRENCY = "CNY";

    private static final String BILLING_MODE = "按卡每小时";

    /** 采集结果中的真实核验时间取固定时刻，使到期时间可独立算出。 */
    private static final Instant VERIFIED_AT = Instant.parse("2026-12-12T04:00:00Z");

    /** 采集记录时间：由时钟替身固定，使列表排序可独立算出。 */
    private static final Instant EARLIER_RECORDED_AT = Instant.parse("2026-12-12T09:00:00Z");

    private static final Instant LATER_RECORDED_AT = Instant.parse("2026-12-12T10:00:00Z");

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
     * 本地测试替身：模拟第三方平台接入适配器，返回准备好的采集结果，
     * 并记录收到的采集目标，供测试核对内部采集接口传入的关联方案与平台。
     */
    private static class StubCollector implements ThirdPlatformCollector {

        private QuoteCollectionResult nextResult;

        private QuoteCollectionTarget lastTarget;

        @Override
        public QuoteCollectionResult collect(QuoteCollectionTarget target) {
            this.lastTarget = target;
            return nextResult;
        }
    }

    @Test
    void successfulCollectionSavesQuoteAndSuccessRunTraceableToSource() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, PLATFORM_NAME, PLATFORM_SOURCE, null),
                createGpuModel(adminSession));
        when(clockProvider.now()).thenReturn(EARLIER_RECORDED_AT);

        StubCollector collector = new StubCollector();
        collector.nextResult = successResult(offerId);
        QuoteCollectionOutcome outcome = quoteCollectionService.collect(collector, offerId);

        // 采集目标来自本票关联的方案与平台，适配器拿到的是对应方案。
        assertThat(collector.lastTarget.offerId()).isEqualTo(offerId);
        assertThat(collector.lastTarget.platformName()).isEqualTo(PLATFORM_NAME);
        assertThat(collector.lastTarget.offerSourceUrl()).isEqualTo(OFFER_SOURCE);

        // 库内回查：报价按 2-7 统一登记保存，默认有效期 24 小时从真实核验时间起算。
        Map<String, Object> quoteRow = jdbcTemplate.queryForMap(
                "SELECT offer_id, source_url, currency, billing_mode, unit_price, fixed_fee, "
                        + "billing_quantity, mandatory_fee, verified_at, expires_at FROM reference_quote "
                        + "WHERE offer_id = ?", offerId);
        assertThat(((Number) quoteRow.get("OFFER_ID")).longValue()).isEqualTo(offerId);
        assertThat(quoteRow.get("SOURCE_URL")).isEqualTo(QUOTE_SOURCE);
        assertThat(quoteRow.get("CURRENCY")).isEqualTo(CURRENCY);
        assertThat(quoteRow.get("BILLING_MODE")).isEqualTo(BILLING_MODE);
        assertThat((BigDecimal) quoteRow.get("UNIT_PRICE")).isEqualByComparingTo("9.90");
        assertThat((BigDecimal) quoteRow.get("FIXED_FEE")).isEqualByComparingTo("120.00");
        assertThat((BigDecimal) quoteRow.get("BILLING_QUANTITY")).isEqualByComparingTo("8");
        assertThat((BigDecimal) quoteRow.get("MANDATORY_FEE")).isEqualByComparingTo("30.00");
        assertThat(((Timestamp) quoteRow.get("VERIFIED_AT")).toInstant()).isEqualTo(VERIFIED_AT);
        assertThat(((Timestamp) quoteRow.get("EXPIRES_AT")).toInstant())
                .isEqualTo(VERIFIED_AT.plus(24, ChronoUnit.HOURS));

        // 库内回查：成功采集记录指向该平台与方案，记录时间取真实时钟。
        long runId = outcome.collectionRunId();
        assertThat(runId).isPositive();
        Map<String, Object> runRow = jdbcTemplate.queryForMap(
                "SELECT platform_id, recorded_at, status, reason, offer_id FROM collection_run WHERE id = ?",
                runId);
        assertThat(((Number) runRow.get("PLATFORM_ID")).longValue())
                .isEqualTo(platformIdOf(PLATFORM_SOURCE));
        assertThat(((Timestamp) runRow.get("RECORDED_AT")).toInstant()).isEqualTo(EARLIER_RECORDED_AT);
        assertThat(runRow.get("STATUS")).isEqualTo("SUCCESS");
        assertThat(runRow.get("REASON")).isNull();
        assertThat(((Number) runRow.get("OFFER_ID")).longValue()).isEqualTo(offerId);

        // 真实管理员 HTTP 请求核对：采集记录列表可查到本次成功记录，字段指向方案与平台。
        JsonNode page = dataOf(adminSession, COLLECTION_RUNS_PATH);
        assertThat(page.path("totalItems").asLong()).isEqualTo(1);
        assertThat(page.path("items")).hasSize(1);
        JsonNode item = page.path("items").get(0);
        assertThat(item.path("collectionRunId").asLong()).isEqualTo(runId);
        assertThat(item.path("platformName").asText()).isEqualTo(PLATFORM_NAME);
        assertThat(item.path("recordedAt").asText()).isEqualTo(EARLIER_RECORDED_AT.toString());
        assertThat(item.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(item.path("offerId").asLong()).isEqualTo(offerId);
        // 成功采集不返回原因。
        assertThat(item.has("reason")).isFalse();

        // 来源可追溯：经记录的方案编号回查报价，来源链接与采集结果一致。
        JsonNode quoteView = getData("/api/v1/offers/" + offerId + "/quotes").path("items").get(0);
        assertThat(quoteView.path("sourceUrl").asText()).isEqualTo(QUOTE_SOURCE);
        assertThat(quoteView.path("verifiedAt").asText()).isEqualTo(VERIFIED_AT.toString());
    }

    @Test
    void collectedQuoteExpiresByConfiguredPlatformWindow() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession, PLATFORM_NAME, PLATFORM_SOURCE, null);
        long offerId = createOffer(adminSession, platformId, createGpuModel(adminSession));
        // 2-9 的平台有效期配置：调整只作用于随后登记的报价。
        Map<String, Object> window = new HashMap<>();
        window.put("quoteValidityHours", 48);
        assertThat(put(PLATFORMS_PATH + "/" + platformId + "/quote-window", window, adminSession)
                .statusCode()).isEqualTo(200);
        when(clockProvider.now()).thenReturn(EARLIER_RECORDED_AT);

        StubCollector collector = new StubCollector();
        collector.nextResult = successResult(offerId);
        quoteCollectionService.collect(collector, offerId);

        // 采集登记沿用 2-7 的统一报价登记路径：到期时间按配置后的 48 小时一次算定。
        Timestamp expiresAt = jdbcTemplate.queryForObject(
                "SELECT expires_at FROM reference_quote WHERE offer_id = ?", Timestamp.class, offerId);
        assertThat(expiresAt.toInstant()).isEqualTo(VERIFIED_AT.plus(48, ChronoUnit.HOURS));
    }

    @Test
    void collectionRunsReadRealRowsWithFilterAndPagination() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession);
        long platformId = createPlatform(adminSession, PLATFORM_NAME, PLATFORM_SOURCE, null);
        long otherPlatformId = createPlatform(adminSession, OTHER_PLATFORM_NAME, OTHER_PLATFORM_SOURCE, null);
        long offerId = createOffer(adminSession, platformId, gpuModelId);
        long otherOfferId = createOtherOffer(adminSession, otherPlatformId, gpuModelId);
        when(clockProvider.now()).thenReturn(EARLIER_RECORDED_AT, EARLIER_RECORDED_AT.plus(1, ChronoUnit.MINUTES),
                LATER_RECORDED_AT);

        StubCollector collector = new StubCollector();
        collector.nextResult = successResult(offerId);
        quoteCollectionService.collect(collector, offerId);
        quoteCollectionService.collect(collector, offerId);
        collector.nextResult = successResult(otherOfferId);
        quoteCollectionService.collect(collector, otherOfferId);

        // 全量分页：按记录时间倒序，最新在前。
        JsonNode all = dataOf(adminSession, COLLECTION_RUNS_PATH);
        assertThat(all.path("totalItems").asLong()).isEqualTo(3);
        assertThat(all.path("items")).hasSize(3);
        assertThat(all.path("items").get(0).path("offerId").asLong()).isEqualTo(otherOfferId);
        assertThat(all.path("items").get(0).path("recordedAt").asText()).isEqualTo(LATER_RECORDED_AT.toString());
        assertThat(all.path("items").get(1).path("platformName").asText()).isEqualTo(PLATFORM_NAME);
        assertThat(all.path("items").get(2).path("recordedAt").asText())
                .isEqualTo(EARLIER_RECORDED_AT.toString());

        // 平台筛选：只返回该平台的记录。
        String platform = URLEncoder.encode(PLATFORM_NAME, StandardCharsets.UTF_8);
        JsonNode filtered = dataOf(adminSession, COLLECTION_RUNS_PATH + "?platform=" + platform);
        assertThat(filtered.path("totalItems").asLong()).isEqualTo(2);
        assertThat(filtered.path("items")).hasSize(2);
        assertThat(filtered.path("items")).allSatisfy(
                item -> assertThat(item.path("platformName").asText()).isEqualTo(PLATFORM_NAME));

        // 分页约定：页码从 1 开始，单页条数生效，总页数向上取整。
        JsonNode secondPage = dataOf(adminSession, COLLECTION_RUNS_PATH + "?page=2&pageSize=1");
        assertThat(secondPage.path("page").asInt()).isEqualTo(2);
        assertThat(secondPage.path("pageSize").asInt()).isEqualTo(1);
        assertThat(secondPage.path("totalItems").asLong()).isEqualTo(3);
        assertThat(secondPage.path("totalPages").asInt()).isEqualTo(3);
        assertThat(secondPage.path("items").get(0).path("recordedAt").asText())
                .isEqualTo(EARLIER_RECORDED_AT.plus(1, ChronoUnit.MINUTES).toString());

        // 未知平台名筛选返回空页而不是错误。
        String unknown = URLEncoder.encode("不存在的平台", StandardCharsets.UTF_8);
        JsonNode empty = dataOf(adminSession, COLLECTION_RUNS_PATH + "?platform=" + unknown);
        assertThat(empty.path("items")).isEmpty();
        assertThat(empty.path("totalItems").asLong()).isZero();
    }

    @Test
    void missingOfferIsRejectedWithoutAnyRecord() {
        when(clockProvider.now()).thenReturn(EARLIER_RECORDED_AT);
        StubCollector collector = new StubCollector();
        collector.nextResult = successResult(999999L);

        assertThatThrownBy(() -> quoteCollectionService.collect(collector, 999999L))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.OFFER_NOT_FOUND);
                    assertThat(e.getMessage()).isNotBlank();
                });

        assertThat(runCount()).isZero();
        assertThat(quoteCount()).isZero();
    }

    @Test
    void invalidCollectedResultIsRejectedWithoutAnyRecord() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, PLATFORM_NAME, PLATFORM_SOURCE, null),
                createGpuModel(adminSession));
        when(clockProvider.now()).thenReturn(EARLIER_RECORDED_AT);
        StubCollector collector = new StubCollector();

        // 来源链接缺失：报价不成立，复用 2-7 的校验拒绝。
        collector.nextResult = new QuoteCollectionResult(offerId, null, VERIFIED_AT, CURRENCY,
                BILLING_MODE, new BigDecimal("9.90"), null, null, null);
        assertThatThrownBy(() -> quoteCollectionService.collect(collector, offerId))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_SOURCE));

        // 核验时间缺失：采集结果不成立。
        collector.nextResult = new QuoteCollectionResult(offerId, QUOTE_SOURCE, null, CURRENCY,
                BILLING_MODE, new BigDecimal("9.90"), null, null, null);
        assertThatThrownBy(() -> quoteCollectionService.collect(collector, offerId))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_QUOTE));

        // 采集结果关联的方案编号与目标方案不一致：接入实现有误，整批拒绝。
        collector.nextResult = new QuoteCollectionResult(offerId + 1, QUOTE_SOURCE, VERIFIED_AT, CURRENCY,
                BILLING_MODE, new BigDecimal("9.90"), null, null, null);
        assertThatThrownBy(() -> quoteCollectionService.collect(collector, offerId))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));

        // 采集失败不写入报价，也不留下成功采集记录；失败记录由 2-12 负责。
        assertThat(runCount()).isZero();
        assertThat(quoteCount()).isZero();
    }

    private QuoteCollectionResult successResult(long offerId) {
        return new QuoteCollectionResult(offerId, QUOTE_SOURCE, VERIFIED_AT, CURRENCY, BILLING_MODE,
                new BigDecimal("9.90"), new BigDecimal("120.00"), new BigDecimal("8"), new BigDecimal("30.00"));
    }

    private long runCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM collection_run", Long.class);
        return count == null ? 0L : count;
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

    private JsonNode getData(String path) throws Exception {
        return dataOf(null, path);
    }

    private long createPlatform(String sessionId, String name, String sourceUrl, Integer quoteValidityHours)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("mainlandChinaVerified", true);
        body.put("sourceUrl", sourceUrl);
        if (quoteValidityHours != null) {
            body.put("quoteValidityHours", quoteValidityHours);
        }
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
        HttpResponse<String> response = post(OFFERS_PATH, body, sessionId);
        assertThat(response.statusCode()).as("准备数据应创建方案成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("offerId").asLong();
    }

    private long createOtherOffer(String sessionId, long platformId, long gpuModelId) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("platformId", platformId);
        body.put("gpuModelId", gpuModelId);
        body.put("gpuCount", 8);
        body.put("configuration", CONFIGURATION);
        body.put("sourceUrl", "https://www.xinghe-compute.cn/gpu/h100-8/");
        HttpResponse<String> response = post(OFFERS_PATH, body, sessionId);
        assertThat(response.statusCode()).as("准备数据应创建第二个平台方案成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("offerId").asLong();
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

    private String url(String pathAndQuery) {
        return "http://localhost:" + port + pathAndQuery;
    }
}
