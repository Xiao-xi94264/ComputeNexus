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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 06 票验收：管理员维护算力租赁方案配置，公开详情能看到已核对配置与待核验报价。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移。第三方平台与 GPU 型号一律经 03、04 票的
 * 真实管理接口建立，方案再引用它们；身份来自 foundation/06 的真实种子与真实登录会话。
 *
 * <p>验收口径：首次录入的方案处于待核验报价，公开详情返回配置、来源与入口状态，
 * 不返回未经核验的价格与尚未确认可用的入口地址；重复组合、来源不合规与引用缺失分别拒绝且不写库。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OfferConfigurationTest {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "offer-configuration-" + UUID.randomUUID();

    private static final String OFFERS_PATH = "/api/v1/admin/offers";

    private static final String PLATFORMS_PATH = "/api/v1/admin/platforms";

    private static final String GPU_MODELS_PATH = "/api/v1/admin/gpu-models";

    private static final String PLATFORM_NAME = "青云 GPU 云";

    private static final String PLATFORM_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/";

    private static final String GPU_MODEL_NAME = "NVIDIA H100";

    private static final String GPU_MODEL_SOURCE = "https://www.nvidia.com/zh-cn/data-center/h100/";

    private static final String OFFER_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/h100-8/";

    private static final String RENTAL_ENTRY = "https://console.qingcloud.com/gpu/rent/h100-8/";

    private static final String CONFIGURATION = "8 卡 H100，96 vCPU，1.5TB 内存，30TB NVMe";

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
    void adminCreatesOfferAndPublicDetailShowsCheckedConfigurationWithPendingQuote() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);

        HttpResponse<String> response = post(OFFERS_PATH,
                payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession);

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");

        JsonNode data = body.path("data");
        long offerId = data.path("offerId").asLong();
        assertThat(offerId).isPositive();
        assertThat(data.path("platformId").asLong()).isEqualTo(platformId);
        assertThat(data.path("platformName").asText()).isEqualTo(PLATFORM_NAME);
        assertThat(data.path("gpuModelId").asLong()).isEqualTo(gpuModelId);
        assertThat(data.path("gpuModel").asText()).isEqualTo(GPU_MODEL_NAME);
        assertThat(data.path("gpuCount").asInt()).isEqualTo(8);
        assertThat(data.path("configuration").asText()).isEqualTo(CONFIGURATION);
        assertThat(data.path("sourceUrl").asText()).isEqualTo(OFFER_SOURCE);
        assertThat(data.path("rentalEntryUrl").asText()).isEqualTo(RENTAL_ENTRY);
        // 首次录入的官方租赁入口尚未核对，初始状态由规格 2.3 固定。
        assertThat(data.path("entryStatus").asText()).isEqualTo("UNCONFIRMED");

        // 数据库回查：平台、型号、卡数、配置、来源与入口均被保存。
        Map<String, Object> row = offerRow(offerId);
        assertThat(((Number) row.get("PLATFORM_ID")).longValue()).isEqualTo(platformId);
        assertThat(((Number) row.get("GPU_MODEL_ID")).longValue()).isEqualTo(gpuModelId);
        assertThat(((Number) row.get("GPU_COUNT")).intValue()).isEqualTo(8);
        assertThat(row.get("CONFIGURATION")).isEqualTo(CONFIGURATION);
        assertThat(row.get("SOURCE_URL")).isEqualTo(OFFER_SOURCE);
        assertThat(row.get("RENTAL_ENTRY_URL")).isEqualTo(RENTAL_ENTRY);
        assertThat(row.get("ENTRY_STATUS")).isEqualTo("UNCONFIRMED");
        assertThat(offerCount()).isEqualTo(1);
    }

    @Test
    void anonymousPublicDetailShowsPendingQuoteWithoutPriceOrEntryUrl() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession));

        // 未登录用户直接读取公开详情：同一次响应即可核对配置、来源与待核验报价状态。
        HttpResponse<String> response = get("/api/v1/offers/" + offerId, null);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode data = objectMapper.readTree(response.body()).path("data");
        assertThat(data.path("offerId").asLong()).isEqualTo(offerId);
        assertThat(data.path("platformName").asText()).isEqualTo(PLATFORM_NAME);
        assertThat(data.path("gpuModel").asText()).isEqualTo(GPU_MODEL_NAME);
        assertThat(data.path("gpuCount").asInt()).isEqualTo(8);
        assertThat(data.path("configuration").asText()).isEqualTo(CONFIGURATION);
        assertThat(data.path("sourceUrl").asText()).isEqualTo(OFFER_SOURCE);
        assertThat(data.path("entryStatus").asText()).isEqualTo("UNCONFIRMED");

        JsonNode quote = data.path("latestQuote");
        assertThat(quote.path("status").asText()).isEqualTo("PENDING_VERIFICATION");
        // 未经核验的价格、核验时间与报价来源一律不出现。
        assertThat(quote.has("currency")).isFalse();
        assertThat(quote.has("unitPrice")).isFalse();
        assertThat(quote.has("fixedFee")).isFalse();
        assertThat(quote.has("billingQuantity")).isFalse();
        assertThat(quote.has("mandatoryFee")).isFalse();
        assertThat(quote.has("verifiedAt")).isFalse();
        assertThat(quote.has("expiresAt")).isFalse();
        assertThat(quote.has("sourceUrl")).isFalse();

        // 尚未确认可用的入口只暴露状态，不给出可跳转地址。
        assertThat(data.has("rentalEntryUrl")).isFalse();
    }

    @Test
    void duplicateCombinationIsRejectedButDifferentConfigurationIsAccepted() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);
        createOffer(adminSession, platformId, gpuModelId);

        HttpResponse<String> duplicate = post(OFFERS_PATH,
                payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession);

        assertError(duplicate, 409, "DUPLICATE_RECORD");
        assertThat(offerCount()).isEqualTo(1);

        // 唯一约束含配套配置：同平台、同来源、同型号、同卡数但配置不同是另一条方案。
        HttpResponse<String> otherConfiguration = post(OFFERS_PATH,
                payload(platformId, gpuModelId, 8, CONFIGURATION + "（高带宽）", OFFER_SOURCE, RENTAL_ENTRY),
                adminSession);
        assertThat(otherConfiguration.statusCode()).isEqualTo(201);

        // 卡数不同同样属于另一条方案。
        HttpResponse<String> otherGpuCount = post(OFFERS_PATH,
                payload(platformId, gpuModelId, 4, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession);
        assertThat(otherGpuCount.statusCode()).isEqualTo(201);

        assertThat(offerCount()).isEqualTo(3);
    }

    @Test
    void invalidSourceOrEntryUrlOnCreateIsRejectedWithoutWriting() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);

        for (String invalidSource : List.of(
                "ftp://www.qingcloud.com/products/gpu-cloud/h100-8/",
                "/products/gpu-cloud/h100-8/",
                "www.qingcloud.com/products/gpu-cloud/h100-8/",
                "https://",
                " " + OFFER_SOURCE,
                OFFER_SOURCE + " ",
                "https://www.qingcloud.com/" + "a".repeat(1100))) {
            assertError(post(OFFERS_PATH,
                    payload(platformId, gpuModelId, 8, CONFIGURATION, invalidSource, RENTAL_ENTRY), adminSession),
                    422, "INVALID_SOURCE");
        }

        // 官方租赁入口同样是可核对的地址，不合规时按来源问题拒绝。
        assertError(post(OFFERS_PATH,
                payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, "javascript:alert(1)"), adminSession),
                422, "INVALID_SOURCE");

        // 缺少来源链接与缺少入口地址都不写入。
        Map<String, Object> missingSource = payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE,
                RENTAL_ENTRY);
        missingSource.remove("sourceUrl");
        assertError(post(OFFERS_PATH, missingSource, adminSession), 422, "INVALID_SOURCE");

        // 显式给出空白入口地址属于「提供了但不合规」；完全省略入口地址则由下一个用例覆盖。
        assertError(post(OFFERS_PATH,
                payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, "   "), adminSession),
                422, "INVALID_SOURCE");

        assertThat(offerCount()).isZero();
    }

    @Test
    void entryUrlMayBeOmittedOnCreate() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);

        // 入口地址尚未提供的方案仍可登记：V6 允许空，公开查询只暴露入口状态。
        HttpResponse<String> response = post(OFFERS_PATH,
                payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, null), adminSession);

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode data = objectMapper.readTree(response.body()).path("data");
        long offerId = data.path("offerId").asLong();
        assertThat(data.path("entryStatus").asText()).isEqualTo("UNCONFIRMED");
        assertThat(data.path("rentalEntryUrl").isNull()).isTrue();

        Map<String, Object> row = offerRow(offerId);
        assertThat(row.get("RENTAL_ENTRY_URL")).isNull();
        assertThat(row.get("ENTRY_STATUS")).isEqualTo("UNCONFIRMED");

        HttpResponse<String> detail = get("/api/v1/offers/" + offerId, null);
        assertThat(detail.statusCode()).isEqualTo(200);
        JsonNode detailData = objectMapper.readTree(detail.body()).path("data");
        assertThat(detailData.path("entryStatus").asText()).isEqualTo("UNCONFIRMED");
        assertThat(detailData.has("rentalEntryUrl")).isFalse();
    }

    @Test
    void unknownPlatformOrGpuModelReturnsNotFound() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);

        assertError(post(OFFERS_PATH,
                payload(999999L, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                404, "PLATFORM_NOT_FOUND");

        assertError(post(OFFERS_PATH,
                payload(platformId, 999999L, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                404, "GPU_MODEL_NOT_FOUND");

        assertThat(offerCount()).isZero();
    }

    @Test
    void adminUpdatesOfferInPlace() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);
        long offerId = createOffer(adminSession, platformId, gpuModelId);

        String updatedSource = "https://www.qingcloud.com/products/gpu-cloud/h100-4/";
        String updatedEntry = "https://console.qingcloud.com/gpu/rent/h100-4/";
        HttpResponse<String> response = put(OFFERS_PATH + "/" + offerId,
                payload(platformId, gpuModelId, 4, "4 卡 H100，48 vCPU，768GB 内存", updatedSource, updatedEntry),
                adminSession);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode data = objectMapper.readTree(response.body()).path("data");
        assertThat(data.path("offerId").asLong()).isEqualTo(offerId);
        assertThat(data.path("gpuCount").asInt()).isEqualTo(4);
        assertThat(data.path("configuration").asText()).isEqualTo("4 卡 H100，48 vCPU，768GB 内存");
        assertThat(data.path("sourceUrl").asText()).isEqualTo(updatedSource);
        assertThat(data.path("rentalEntryUrl").asText()).isEqualTo(updatedEntry);

        // 原位更新：编号与记录数量不变。
        Map<String, Object> row = offerRow(offerId);
        assertThat(((Number) row.get("GPU_COUNT")).intValue()).isEqualTo(4);
        assertThat(row.get("CONFIGURATION")).isEqualTo("4 卡 H100，48 vCPU，768GB 内存");
        assertThat(row.get("SOURCE_URL")).isEqualTo(updatedSource);
        assertThat(row.get("RENTAL_ENTRY_URL")).isEqualTo(updatedEntry);
        assertThat(offerCount()).isEqualTo(1);
    }

    @Test
    void changedEntryUrlResetsConfirmedAvailableEntryToUnconfirmed() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);
        long offerId = createOffer(adminSession, platformId, gpuModelId);
        // 13 票提供入口状态维护；本票只验证地址变更后的回落，直接置入库内既有状态。
        markEntryStatus(offerId, "CONFIRMED_AVAILABLE");

        // 地址未变：保持已确认可用。
        HttpResponse<String> unchanged = put(OFFERS_PATH + "/" + offerId,
                payload(platformId, gpuModelId, 8, CONFIGURATION + "（续租）", OFFER_SOURCE, RENTAL_ENTRY),
                adminSession);
        assertThat(unchanged.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(unchanged.body()).path("data").path("entryStatus").asText())
                .isEqualTo("CONFIRMED_AVAILABLE");

        // 地址变更：回到尚未确认可用，等管理员核对新地址。
        String newEntry = "https://console.qingcloud.com/gpu/rent/h100-8-v2/";
        HttpResponse<String> changed = put(OFFERS_PATH + "/" + offerId,
                payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, newEntry), adminSession);
        assertThat(changed.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(changed.body()).path("data").path("entryStatus").asText())
                .isEqualTo("UNCONFIRMED");
        assertThat(offerRow(offerId).get("ENTRY_STATUS")).isEqualTo("UNCONFIRMED");
    }

    @Test
    void unknownOfferReturnsNotFoundWithoutWriting() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);

        assertError(put(OFFERS_PATH + "/999999",
                payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                404, "OFFER_NOT_FOUND");

        // 路径资源先于请求体引用判定：方案与引用的平台都不存在时，报方案不存在。
        assertError(put(OFFERS_PATH + "/999999",
                payload(999999L, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                404, "OFFER_NOT_FOUND");

        assertThat(offerCount()).isZero();
    }

    @Test
    void updateRejectedWhenCombinationCollidesWithAnotherOffer() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);
        long firstOfferId = createOffer(adminSession, platformId, gpuModelId);
        String otherConfiguration = CONFIGURATION + "（高带宽）";
        long secondOfferId = createOffer(adminSession, platformId, gpuModelId, otherConfiguration);

        // 把第二条方案改成与第一条完全相同的组合：拒绝且两条记录都保持原值。
        HttpResponse<String> response = put(OFFERS_PATH + "/" + secondOfferId,
                payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession);

        assertError(response, 409, "DUPLICATE_RECORD");
        assertThat(offerCount()).isEqualTo(2);
        assertThat(offerRow(firstOfferId).get("CONFIGURATION")).isEqualTo(CONFIGURATION);
        assertThat(offerRow(secondOfferId).get("CONFIGURATION")).isEqualTo(otherConfiguration);
    }

    @Test
    void invalidSourceOnUpdateKeepsOriginalRecord() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);
        long offerId = createOffer(adminSession, platformId, gpuModelId);

        HttpResponse<String> response = put(OFFERS_PATH + "/" + offerId,
                payload(platformId, gpuModelId, 4, "被覆盖的配置", "ftp://www.qingcloud.com/h100-4/", RENTAL_ENTRY),
                adminSession);

        assertError(response, 422, "INVALID_SOURCE");

        // 拒绝后原记录保持原值。
        Map<String, Object> row = offerRow(offerId);
        assertThat(((Number) row.get("GPU_COUNT")).intValue()).isEqualTo(8);
        assertThat(row.get("CONFIGURATION")).isEqualTo(CONFIGURATION);
        assertThat(row.get("SOURCE_URL")).isEqualTo(OFFER_SOURCE);
        assertThat(row.get("RENTAL_ENTRY_URL")).isEqualTo(RENTAL_ENTRY);
        assertThat(offerCount()).isEqualTo(1);
    }

    @Test
    void anonymousAndNonAdminCannotWrite() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);
        Map<String, Object> body = payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY);

        assertError(post(OFFERS_PATH, body, null), 401, "AUTH_REQUIRED");
        assertError(post(OFFERS_PATH, body, login(FoundationSeedService.DEMO_MEMBER_USERNAME)), 403, "FORBIDDEN");
        assertError(post(OFFERS_PATH, body, login(FoundationSeedService.DEMO_OWNER_USERNAME)), 403, "FORBIDDEN");

        assertError(put(OFFERS_PATH + "/1", body, null), 401, "AUTH_REQUIRED");
        assertError(put(OFFERS_PATH + "/1", body, login(FoundationSeedService.DEMO_MEMBER_USERNAME)),
                403, "FORBIDDEN");

        // 门禁先于请求体校验：普通成员提交空名称也先按 403 拒绝。
        assertError(post(OFFERS_PATH, payload(platformId, gpuModelId, 8, "", OFFER_SOURCE, RENTAL_ENTRY),
                login(FoundationSeedService.DEMO_MEMBER_USERNAME)), 403, "FORBIDDEN");

        assertThat(offerCount()).isZero();
    }

    @Test
    void invalidInputIsRejectedAsBadRequest() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);

        assertError(post(OFFERS_PATH,
                payload(null, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                400, "INVALID_INPUT");
        assertError(post(OFFERS_PATH,
                payload(platformId, null, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                400, "INVALID_INPUT");
        assertError(post(OFFERS_PATH,
                payload(platformId, gpuModelId, 0, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                400, "INVALID_INPUT");
        assertError(post(OFFERS_PATH,
                payload(platformId, gpuModelId, null, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                400, "INVALID_INPUT");
        assertError(post(OFFERS_PATH,
                payload(platformId, gpuModelId, 8, " ", OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                400, "INVALID_INPUT");
        // 超出 V6 列宽的配套配置按入参不合法拒绝，不交给数据库报错。
        assertError(post(OFFERS_PATH,
                payload(platformId, gpuModelId, 8, "C".repeat(501), OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                400, "INVALID_INPUT");
        assertError(put(OFFERS_PATH + "/abc",
                payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                400, "INVALID_INPUT");
        assertError(put(OFFERS_PATH + "/0",
                payload(platformId, gpuModelId, 8, CONFIGURATION, OFFER_SOURCE, RENTAL_ENTRY), adminSession),
                400, "INVALID_INPUT");

        assertThat(offerCount()).isZero();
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

    private long createOffer(String sessionId, long platformId, long gpuModelId) throws Exception {
        return createOffer(sessionId, platformId, gpuModelId, CONFIGURATION);
    }

    private long createOffer(String sessionId, long platformId, long gpuModelId, String configuration)
            throws Exception {
        HttpResponse<String> response = post(OFFERS_PATH,
                payload(platformId, gpuModelId, 8, configuration, OFFER_SOURCE, RENTAL_ENTRY), sessionId);
        assertThat(response.statusCode()).as("准备数据应创建方案成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("offerId").asLong();
    }

    private Map<String, Object> payload(Long platformId, Long gpuModelId, Integer gpuCount,
                                        String configuration, String sourceUrl, String rentalEntryUrl) {
        Map<String, Object> body = new HashMap<>();
        if (platformId != null) {
            body.put("platformId", platformId);
        }
        if (gpuModelId != null) {
            body.put("gpuModelId", gpuModelId);
        }
        if (gpuCount != null) {
            body.put("gpuCount", gpuCount);
        }
        body.put("configuration", configuration);
        body.put("sourceUrl", sourceUrl);
        body.put("rentalEntryUrl", rentalEntryUrl);
        return body;
    }

    private void markEntryStatus(long offerId, String status) {
        jdbcTemplate.update("UPDATE offer SET entry_status = ? WHERE id = ?", status, offerId);
    }

    private Map<String, Object> offerRow(long offerId) {
        return jdbcTemplate.queryForMap("""
                SELECT platform_id, gpu_model_id, gpu_count, configuration,
                       source_url, rental_entry_url, entry_status
                FROM offer WHERE id = ?
                """, offerId);
    }

    private long offerCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM offer", Long.class);
        return count == null ? 0L : count;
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
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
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
