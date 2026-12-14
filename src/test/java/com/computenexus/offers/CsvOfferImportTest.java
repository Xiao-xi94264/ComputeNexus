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
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * CSV 逐条导入算力租赁方案及参考报价的验收。
 *
 * <p>接缝是 {@code POST /api/v1/admin/offer-imports}：库内结果一律用独立 SQL 回查，
 * 不从接口响应推断。第三方平台与 GPU 型号经 03、04 票的真实管理接口建立，
 * 既有方案与报价经 06、07 票的真实接口登记，身份来自 foundation/06 的真实种子与登录会话。
 *
 * <p>验收口径：一次混合批次同时返回已登记、原样重复与拒绝及原因；失败行不产生任何部分写入；
 * 超过 100 条数据行整批拒绝且零写入；100 条边界可整批登记；非管理员请求在解析 CSV 之前被拒；
 * 到期时间按行内真实核验时间加平台有效期计算，与导入时刻无关。
 *
 * <p>CSV 列格式为已确认的「自定，待复核」口径：UTF-8 文本，{@code text/csv} 请求体，
 * 首行固定表头 {@code platformId,gpuModelId,gpuCount,configuration,offerSourceUrl,
 * rentalEntryUrl,quoteSourceUrl,verifiedAt,currency,billingMode,unitPrice,fixedFee,
 * billingQuantity,mandatoryFee}，逗号分隔，可选列留空即缺失。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CsvOfferImportTest {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "csv-import-" + UUID.randomUUID();

    private static final String IMPORT_PATH = "/api/v1/admin/offer-imports";

    private static final String CSV_HEADERS =
            "platformId,gpuModelId,gpuCount,configuration,offerSourceUrl,rentalEntryUrl,"
                    + "quoteSourceUrl,verifiedAt,currency,billingMode,unitPrice,fixedFee,"
                    + "billingQuantity,mandatoryFee";

    private static final String PLATFORM_NAME = "青云 GPU 云";

    private static final String PLATFORM_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/";

    private static final String GPU_MODEL_NAME = "NVIDIA H100";

    private static final String GPU_MODEL_SOURCE = "https://www.nvidia.com/zh-cn/data-center/h100/";

    private static final String OFFER_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/h100-8/";

    private static final String CONFIGURATION = "8 卡 H100，96 vCPU，1.5TB 内存，30TB NVMe";

    private static final String QUOTE_SOURCE = "https://www.qingcloud.com/pricing/gpu/h100-8/";

    private static final String CURRENCY = "CNY";

    private static final String BILLING_MODE = "按卡每小时";

    private static final String UNIT_PRICE = "9.90";

    private static final String FIXED_FEE = "120.00";

    private static final String BILLING_QUANTITY = "8";

    private static final String MANDATORY_FEE = "30.00";

    /** 既有方案与报价的核验时间取固定时刻，使重复与到期判定可独立算出。 */
    private static final Instant VERIFIED_AT = Instant.parse("2026-12-12T04:00:00Z");

    @LocalServerPort
    private int port;

    @Autowired
    private FoundationSeedService foundationSeedService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private ClockProvider clockProvider;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private long platformId;

    private long gpuModelId;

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
        platformId = 0;
        gpuModelId = 0;
    }

    @Test
    void mixedBatchReturnsRegisteredDuplicateAndRejectedReceipts() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        platformId = createPlatform(adminSession, null);
        gpuModelId = createGpuModel(adminSession);
        // 既有方案与报价：行内组合与报价内容与其完全一致时，按库中原样重复处理。
        long existingOfferId = createOffer(adminSession, platformId, gpuModelId, CONFIGURATION, OFFER_SOURCE);
        long existingQuoteId = registerQuote(adminSession, existingOfferId, VERIFIED_AT);

        String row1 = row(8, "批量配置 甲", "https://www.qingcloud.com/products/gpu-cloud/h100-8-a/",
                QUOTE_SOURCE, VERIFIED_AT.toString(), UNIT_PRICE);
        String row2 = row(8, "批量配置 甲", "https://www.qingcloud.com/products/gpu-cloud/h100-8-a/",
                QUOTE_SOURCE, VERIFIED_AT.toString(), UNIT_PRICE);
        String row3 = row(8, CONFIGURATION, OFFER_SOURCE,
                QUOTE_SOURCE, VERIFIED_AT.toString(), UNIT_PRICE);
        String row4 = row(8, "批量配置 乙", "https://www.qingcloud.com/products/gpu-cloud/h100-8-b/",
                QUOTE_SOURCE, VERIFIED_AT.plus(1, ChronoUnit.HOURS).toString(), UNIT_PRICE);
        String row5 = row(8, "批量配置 乙", "https://www.qingcloud.com/products/gpu-cloud/h100-8-b/",
                QUOTE_SOURCE, VERIFIED_AT.plus(1, ChronoUnit.HOURS).toString(), "11.50");
        // 拒绝行：方案部分合法，但核验时间格式不成立；该行不得留下任何部分写入。
        String row6 = row(8, "拒绝行配置", "https://www.qingcloud.com/products/gpu-cloud/h100-8-x/",
                QUOTE_SOURCE, "2026-12-12 06:00:00", UNIT_PRICE);
        String csv = csv(row1, row2, row3, row4, row5, row6);

        HttpResponse<String> response = postCsv(IMPORT_PATH, csv, adminSession);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        JsonNode items = body.path("data").path("items");
        assertThat(items).hasSize(6);

        assertThat(items.get(0).path("rowNumber").asInt()).isEqualTo(1);
        assertThat(items.get(0).path("status").asText()).isEqualTo("REGISTERED");
        assertThat(items.get(0).path("offerId").asLong()).isPositive();
        assertThat(items.get(0).path("quoteId").asLong()).isPositive();

        // 批内原样重复：与第 1 行同方案、同核验时间、同内容，返回同一份报价。
        assertThat(items.get(1).path("status").asText()).isEqualTo("DUPLICATE");
        assertThat(items.get(1).path("offerId").asLong()).isEqualTo(items.get(0).path("offerId").asLong());
        assertThat(items.get(1).path("quoteId").asLong()).isEqualTo(items.get(0).path("quoteId").asLong());

        // 库内原样重复：与既有方案及报价完全一致，返回已有报价编号。
        assertThat(items.get(2).path("status").asText()).isEqualTo("DUPLICATE");
        assertThat(items.get(2).path("offerId").asLong()).isEqualTo(existingOfferId);
        assertThat(items.get(2).path("quoteId").asLong()).isEqualTo(existingQuoteId);

        assertThat(items.get(3).path("status").asText()).isEqualTo("REGISTERED");
        assertThat(items.get(3).path("offerId").asLong()).isPositive();

        // 同方案同核验时间但内容不同：拒绝，不覆盖第 4 行刚登记的报价。
        assertThat(items.get(4).path("status").asText()).isEqualTo("REJECTED");
        assertThat(items.get(4).path("errorCode").asText()).isEqualTo("QUOTE_CONFLICT");
        assertThat(items.get(4).path("message").asText()).isNotBlank();

        // 报价不成立：拒绝并给出原因。
        assertThat(items.get(5).path("status").asText()).isEqualTo("REJECTED");
        assertThat(items.get(5).path("errorCode").asText()).isEqualTo("INVALID_QUOTE");
        assertThat(items.get(5).path("message").asText()).isNotBlank();

        // 库内回查：登记行各留下一条方案与报价；重复行不再新增；冲突行与拒绝行零写入。
        long row1OfferId = items.get(0).path("offerId").asLong();
        assertThat(quoteCount(row1OfferId)).isEqualTo(1);
        assertThat(quoteCount(items.get(3).path("offerId").asLong())).isEqualTo(1);
        assertThat(quoteCount(existingOfferId)).isEqualTo(1);
        assertThat(offerCountByConfiguration("拒绝行配置")).isZero();
        assertThat(offerCountByConfiguration("批量配置 乙")).isEqualTo(1);
        assertThat(totalOfferCount()).isEqualTo(3);
        assertThat(totalQuoteCount()).isEqualTo(3);

        // 第 4 行的报价内容保持首登记值：冲突行既未覆盖也未追加。
        Map<String, Object> row4Quote = jdbcTemplate.queryForMap(
                "SELECT unit_price, verified_at FROM reference_quote WHERE offer_id = ?",
                items.get(3).path("offerId").asLong());
        assertThat((BigDecimal) row4Quote.get("UNIT_PRICE")).isEqualByComparingTo(UNIT_PRICE);
        assertThat(((Timestamp) row4Quote.get("VERIFIED_AT")).toInstant())
                .isEqualTo(VERIFIED_AT.plus(1, ChronoUnit.HOURS));
    }

    @Test
    void expiryFollowsCsvVerifiedTimeNotImportTime() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        // 平台有效期 6 小时；导入时刻（模拟时钟）晚于核验时间 2 小时，
        // 到期时间必须按核验时间加 6 小时，而不是导入时间加 6 小时。
        platformId = createPlatform(adminSession, 6);
        gpuModelId = createGpuModel(adminSession);
        Instant verifiedAt = Instant.parse("2026-12-12T00:00:00Z");
        when(clockProvider.now()).thenReturn(verifiedAt.plus(2, ChronoUnit.HOURS));

        String csv = csv(row(8, "核验时间配置", "https://www.qingcloud.com/products/gpu-cloud/h100-8-t/",
                QUOTE_SOURCE, verifiedAt.toString(), UNIT_PRICE));

        HttpResponse<String> response = postCsv(IMPORT_PATH, csv, adminSession);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode items = objectMapper.readTree(response.body()).path("data").path("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).path("status").asText()).isEqualTo("REGISTERED");
        long offerId = items.get(0).path("offerId").asLong();

        // 库内回查：到期时间 = 核验时间 + 6 小时，与导入时刻无关。
        Map<String, Object> quote = jdbcTemplate.queryForMap(
                "SELECT verified_at, expires_at FROM reference_quote WHERE offer_id = ?", offerId);
        assertThat(((Timestamp) quote.get("VERIFIED_AT")).toInstant()).isEqualTo(verifiedAt);
        assertThat(((Timestamp) quote.get("EXPIRES_AT")).toInstant())
                .isEqualTo(verifiedAt.plus(6, ChronoUnit.HOURS));
    }

    @Test
    void batchOfOneHundredRowsIsFullyRegistered() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        platformId = createPlatform(adminSession, null);
        gpuModelId = createGpuModel(adminSession);

        String[] rows = new String[100];
        for (int i = 0; i < 100; i++) {
            rows[i] = row(8, "上限批次配置 " + i,
                    "https://www.qingcloud.com/products/gpu-cloud/batch100-" + i + "/",
                    QUOTE_SOURCE, VERIFIED_AT.toString(), UNIT_PRICE);
        }
        HttpResponse<String> response = postCsv(IMPORT_PATH, csv(rows), adminSession);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode items = objectMapper.readTree(response.body()).path("data").path("items");
        assertThat(items).hasSize(100);
        for (int i = 0; i < 100; i++) {
            assertThat(items.get(i).path("status").asText()).isEqualTo("REGISTERED");
        }
        assertThat(totalOfferCount()).isEqualTo(100);
        assertThat(totalQuoteCount()).isEqualTo(100);
    }

    @Test
    void batchOverLimitIsRejectedWithZeroWrites() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        platformId = createPlatform(adminSession, null);
        gpuModelId = createGpuModel(adminSession);

        String[] rows = new String[101];
        for (int i = 0; i < 101; i++) {
            rows[i] = row(8, "超限批次配置 " + i,
                    "https://www.qingcloud.com/products/gpu-cloud/batch101-" + i + "/",
                    QUOTE_SOURCE, VERIFIED_AT.toString(), UNIT_PRICE);
        }
        HttpResponse<String> response = postCsv(IMPORT_PATH, csv(rows), adminSession);

        assertError(response, 400, "BATCH_TOO_LARGE");
        // 整批零写入：先核对数据行数再处理，任何一行都未落库。
        assertThat(totalOfferCount()).isZero();
        assertThat(totalQuoteCount()).isZero();
    }

    @Test
    void nonAdminCannotImportCsv() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        platformId = createPlatform(adminSession, null);
        gpuModelId = createGpuModel(adminSession);
        String csv = csv(row(8, "权限配置", "https://www.qingcloud.com/products/gpu-cloud/auth/",
                QUOTE_SOURCE, VERIFIED_AT.toString(), UNIT_PRICE));

        // 未登录：401 AUTH_REQUIRED。
        assertError(postCsv(IMPORT_PATH, csv, null), 401, "AUTH_REQUIRED");
        // 普通成员与团队负责人：403 FORBIDDEN。
        assertError(postCsv(IMPORT_PATH, csv, login(FoundationSeedService.DEMO_MEMBER_USERNAME)),
                403, "FORBIDDEN");
        assertError(postCsv(IMPORT_PATH, csv, login(FoundationSeedService.DEMO_OWNER_USERNAME)),
                403, "FORBIDDEN");
        // 门禁先于 CSV 解析：非管理员提交格式错误的 CSV 也先按权限拒绝。
        assertError(postCsv(IMPORT_PATH, "不是一份 CSV", login(FoundationSeedService.DEMO_MEMBER_USERNAME)),
                403, "FORBIDDEN");

        assertThat(totalOfferCount()).isZero();
        assertThat(totalQuoteCount()).isZero();
    }

    @Test
    void malformedCsvIsRejectedAsInvalidCsvWithZeroWrites() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        platformId = createPlatform(adminSession, null);
        gpuModelId = createGpuModel(adminSession);

        // 缺表头：直接以数据行开头。
        assertError(postCsv(IMPORT_PATH, row(8, "配置", OFFER_SOURCE, QUOTE_SOURCE,
                VERIFIED_AT.toString(), UNIT_PRICE), adminSession), 400, "INVALID_CSV");
        // 表头列名未知。
        assertError(postCsv(IMPORT_PATH, CSV_HEADERS.replace("unitPrice", "price")
                + "\n" + row(8, "配置", OFFER_SOURCE, QUOTE_SOURCE, VERIFIED_AT.toString(), UNIT_PRICE),
                adminSession), 400, "INVALID_CSV");
        // 数据行列数与表头不一致。
        assertError(postCsv(IMPORT_PATH, CSV_HEADERS + "\n1,2,8,配置\n", adminSession),
                400, "INVALID_CSV");
        // 闭合引号后出现其他字符。
        assertError(postCsv(IMPORT_PATH, CSV_HEADERS + "\n" + row(8, "配置", OFFER_SOURCE,
                QUOTE_SOURCE, VERIFIED_AT.toString(), UNIT_PRICE).replaceFirst("配置", "配置\"残留"),
                adminSession), 400, "INVALID_CSV");
        // 请求体为空。
        assertError(postCsv(IMPORT_PATH, "", adminSession), 400, "INVALID_CSV");

        assertThat(totalOfferCount()).isZero();
        assertThat(totalQuoteCount()).isZero();
    }

    @Test
    void csvWithoutCharsetParameterIsDecodedAsUtf8() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        platformId = createPlatform(adminSession, null);
        gpuModelId = createGpuModel(adminSession);

        // 客户端省略 charset 参数：服务端固定按 UTF-8 解码，中文配置列不能按本地默认字符集误读。
        String csv = csv(row(8, "无字符集声明配置 甲", "https://www.qingcloud.com/products/gpu-cloud/no-charset/",
                QUOTE_SOURCE, VERIFIED_AT.toString(), UNIT_PRICE));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url(IMPORT_PATH)))
                .header("Content-Type", "text/csv")
                .header("Cookie", "JSESSIONID=" + adminSession)
                .POST(HttpRequest.BodyPublishers.ofString(csv, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode items = objectMapper.readTree(response.body()).path("data").path("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).path("status").asText()).isEqualTo("REGISTERED");
        long offerId = items.get(0).path("offerId").asLong();

        // 库内回查：中文配置按 UTF-8 保存为原值，而非乱码。
        String stored = jdbcTemplate.queryForObject(
                "SELECT configuration FROM offer WHERE id = ?", String.class, offerId);
        assertThat(stored).isEqualTo("无字符集声明配置 甲");
    }

    private String csv(String... rows) {
        return CSV_HEADERS + "\n" + String.join("\n", rows) + "\n";
    }

    private String row(int gpuCount, String configuration, String offerSourceUrl,
                       String quoteSourceUrl, String verifiedAt, String unitPrice) {
        return platformId + "," + gpuModelId + "," + gpuCount + ",\"" + configuration + "\"," + offerSourceUrl
                + ",," + quoteSourceUrl + "," + verifiedAt + "," + CURRENCY + ",\"" + BILLING_MODE + "\","
                + unitPrice + "," + FIXED_FEE + "," + BILLING_QUANTITY + "," + MANDATORY_FEE;
    }

    private long registerQuote(String sessionId, long offerId, Instant verifiedAt) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("sourceUrl", QUOTE_SOURCE);
        body.put("verifiedAt", verifiedAt.toString());
        body.put("currency", CURRENCY);
        body.put("billingMode", BILLING_MODE);
        body.put("unitPrice", new BigDecimal(UNIT_PRICE));
        body.put("fixedFee", new BigDecimal(FIXED_FEE));
        body.put("billingQuantity", new BigDecimal(BILLING_QUANTITY));
        body.put("mandatoryFee", new BigDecimal(MANDATORY_FEE));
        HttpResponse<String> response = postJson("/api/v1/admin/offers/" + offerId + "/quotes", body, sessionId);
        assertThat(response.statusCode()).as("准备数据应登记报价成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("quoteId").asLong();
    }

    private long createPlatform(String sessionId, Integer quoteValidityHours) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", PLATFORM_NAME);
        body.put("mainlandChinaVerified", true);
        body.put("sourceUrl", PLATFORM_SOURCE);
        if (quoteValidityHours != null) {
            body.put("quoteValidityHours", quoteValidityHours);
        }
        HttpResponse<String> response = postJson("/api/v1/admin/platforms", body, sessionId);
        assertThat(response.statusCode()).as("准备数据应登记平台成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("platformId").asLong();
    }

    private long createGpuModel(String sessionId) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", GPU_MODEL_NAME);
        body.put("parameters", "显存 80GB HBM3；FP16 989 TFLOPS；功耗 700W");
        body.put("sourceUrl", GPU_MODEL_SOURCE);
        HttpResponse<String> response = postJson("/api/v1/admin/gpu-models", body, sessionId);
        assertThat(response.statusCode()).as("准备数据应维护 GPU 型号成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("gpuModelId").asLong();
    }

    private long createOffer(String sessionId, long platformId, long gpuModelId,
                             String configuration, String sourceUrl) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("platformId", platformId);
        body.put("gpuModelId", gpuModelId);
        body.put("gpuCount", 8);
        body.put("configuration", configuration);
        body.put("sourceUrl", sourceUrl);
        HttpResponse<String> response = postJson("/api/v1/admin/offers", body, sessionId);
        assertThat(response.statusCode()).as("准备数据应创建方案成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("offerId").asLong();
    }

    private long quoteCount(long offerId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reference_quote WHERE offer_id = ?", Long.class, offerId);
        return count == null ? 0L : count;
    }

    private long offerCountByConfiguration(String configuration) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM offer WHERE configuration = ?", Long.class, configuration);
        return count == null ? 0L : count;
    }

    private long totalOfferCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM offer", Long.class);
        return count == null ? 0L : count;
    }

    private long totalQuoteCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reference_quote", Long.class);
        return count == null ? 0L : count;
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private HttpResponse<String> postCsv(String path, String csvBody, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "text/csv; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(csvBody, StandardCharsets.UTF_8));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postJson(String path, Object body, String sessionId) throws Exception {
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

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
