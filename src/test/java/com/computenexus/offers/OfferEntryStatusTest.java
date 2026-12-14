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
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 13 票验收：管理员核对官方租赁入口的状态（确认可用、核实失效、失效后恢复）。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移。第三方平台、GPU 型号与方案一律经 03、04、06 票的
 * 真实管理接口建立，身份来自 foundation/06 的真实种子与真实登录会话；公开详情按未登录用户读取，
 * 以核对入口地址的暴露范围。
 *
 * <p>时钟固定为 {@link #NOW}，参考报价的核验时间与到期时间可复现；入口维护前后的报价行按列取值
 * 逐一比对，用于证明入口状态变更不触碰报价时效。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(OfferEntryStatusTest.FixedClockConfig.class)
class OfferEntryStatusTest {

    /** 固定当前时刻：2026-12-12T00:00:00Z。参考报价的到期时间以此为准。 */
    private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "offer-entry-status-" + UUID.randomUUID();

    private static final String OFFERS_PATH = "/api/v1/admin/offers";

    private static final String PLATFORMS_PATH = "/api/v1/admin/platforms";

    private static final String GPU_MODELS_PATH = "/api/v1/admin/gpu-models";

    private static final String PLATFORM_NAME = "青云 GPU 云";

    private static final String PLATFORM_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/";

    private static final String GPU_MODEL_NAME = "NVIDIA H100";

    private static final String GPU_MODEL_SOURCE = "https://www.nvidia.com/zh-cn/data-center/h100/";

    private static final String OFFER_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/h100-8/";

    private static final String RENTAL_ENTRY = "https://console.qingcloud.com/gpu/rent/h100-8/";

    private static final String CHANGED_RENTAL_ENTRY = "https://console.qingcloud.com/gpu/rent/h100-8-v2/";

    private static final String CONFIGURATION = "8 卡 H100，96 vCPU，1.5TB 内存，30TB NVMe";

    /** 核对入口所依据的公开页面，与方案自身的来源链接不同，用于证明来源链接不被本接口写入。 */
    private static final String VERIFICATION_SOURCE = "https://www.qingcloud.com/products/gpu-cloud/";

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
    void adminConfirmsEntryAvailableAndPublicDetailExposesEntryUrl() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), true);

        // 新建方案的入口尚未核对：公开详情只给出状态，不给出地址。
        JsonNode before = publicDetail(offerId);
        assertThat(before.path("entryStatus").asText()).isEqualTo("UNCONFIRMED");
        assertThat(before.has("rentalEntryUrl")).isFalse();

        HttpResponse<String> response = put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE), adminSession);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        JsonNode data = body.path("data");
        assertThat(data.path("offerId").asLong()).isEqualTo(offerId);
        assertThat(data.path("entryStatus").asText()).isEqualTo("CONFIRMED_AVAILABLE");
        assertThat(data.path("rentalEntryUrl").asText()).isEqualTo(RENTAL_ENTRY);

        Map<String, Object> row = offerRow(offerId);
        assertThat(row.get("ENTRY_STATUS")).isEqualTo("CONFIRMED_AVAILABLE");
        assertThat(row.get("RENTAL_ENTRY_URL")).isEqualTo(RENTAL_ENTRY);

        // 公开详情随入口状态开放地址。
        JsonNode after = publicDetail(offerId);
        assertThat(after.path("entryStatus").asText()).isEqualTo("CONFIRMED_AVAILABLE");
        assertThat(after.path("rentalEntryUrl").asText()).isEqualTo(RENTAL_ENTRY);
    }

    @Test
    void adminConfirmsEntryInvalidAndPublicDetailOnlyShowsStatus() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), true);

        // 尚未确认可用的入口也可直接核实失效（规格 2.3 第一张表第二行）。
        HttpResponse<String> response = put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_INVALID", RENTAL_ENTRY, OFFER_SOURCE), adminSession);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(response.body()).path("data").path("entryStatus").asText())
                .isEqualTo("CONFIRMED_INVALID");

        // 保留已核对的地址供管理员回查，但公开详情只返回入口状态。
        Map<String, Object> row = offerRow(offerId);
        assertThat(row.get("ENTRY_STATUS")).isEqualTo("CONFIRMED_INVALID");
        assertThat(row.get("RENTAL_ENTRY_URL")).isEqualTo(RENTAL_ENTRY);

        JsonNode detail = publicDetail(offerId);
        assertThat(detail.path("entryStatus").asText()).isEqualTo("CONFIRMED_INVALID");
        assertThat(detail.has("rentalEntryUrl")).isFalse();
        assertThat(detail.path("sourceUrl").asText()).isEqualTo(OFFER_SOURCE);
    }

    @Test
    void invalidEntryCanBeConfirmedAvailableAgain() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), true);

        assertThat(put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE), adminSession).statusCode())
                .isEqualTo(200);
        assertThat(put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_INVALID", RENTAL_ENTRY, OFFER_SOURCE), adminSession).statusCode())
                .isEqualTo(200);
        assertThat(publicDetail(offerId).has("rentalEntryUrl")).isFalse();

        // 失效后恢复：地址未变，回到已确认可用并重新开放地址。
        HttpResponse<String> restored = put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE), adminSession);

        assertThat(restored.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(restored.body()).path("data").path("entryStatus").asText())
                .isEqualTo("CONFIRMED_AVAILABLE");
        assertThat(offerRow(offerId).get("ENTRY_STATUS")).isEqualTo("CONFIRMED_AVAILABLE");
        JsonNode detail = publicDetail(offerId);
        assertThat(detail.path("entryStatus").asText()).isEqualTo("CONFIRMED_AVAILABLE");
        assertThat(detail.path("rentalEntryUrl").asText()).isEqualTo(RENTAL_ENTRY);
    }

    @Test
    void changedEntryUrlReturnsToUnconfirmedThenReconfirm() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), true);
        assertThat(put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE), adminSession).statusCode())
                .isEqualTo(200);
        Map<String, Object> beforeChange = offerRow(offerId);

        // 地址变更优先于请求状态：即使请求写已确认可用，也要先回到尚未确认可用等重新核对。
        HttpResponse<String> changed = put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_AVAILABLE", CHANGED_RENTAL_ENTRY, OFFER_SOURCE), adminSession);

        assertThat(changed.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(changed.body()).path("data").path("entryStatus").asText())
                .isEqualTo("UNCONFIRMED");
        Map<String, Object> afterChange = offerRow(offerId);
        assertThat(afterChange.get("ENTRY_STATUS")).isEqualTo("UNCONFIRMED");
        assertThat(afterChange.get("RENTAL_ENTRY_URL")).isEqualTo(CHANGED_RENTAL_ENTRY);
        // 入口维护只写入口字段：平台、型号、卡数、配套配置与方案来源链接保持原值。
        assertThat(afterChange.get("PLATFORM_ID")).isEqualTo(beforeChange.get("PLATFORM_ID"));
        assertThat(afterChange.get("GPU_MODEL_ID")).isEqualTo(beforeChange.get("GPU_MODEL_ID"));
        assertThat(afterChange.get("GPU_COUNT")).isEqualTo(beforeChange.get("GPU_COUNT"));
        assertThat(afterChange.get("CONFIGURATION")).isEqualTo(beforeChange.get("CONFIGURATION"));
        assertThat(afterChange.get("SOURCE_URL")).isEqualTo(beforeChange.get("SOURCE_URL"));
        assertThat(publicDetail(offerId).has("rentalEntryUrl")).isFalse();

        // 核对新地址后再次确认可用：地址未变，状态生效。
        HttpResponse<String> reconfirmed = put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_AVAILABLE", CHANGED_RENTAL_ENTRY, OFFER_SOURCE), adminSession);

        assertThat(reconfirmed.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(reconfirmed.body()).path("data").path("entryStatus").asText())
                .isEqualTo("CONFIRMED_AVAILABLE");
        JsonNode detail = publicDetail(offerId);
        assertThat(detail.path("rentalEntryUrl").asText()).isEqualTo(CHANGED_RENTAL_ENTRY);
    }

    @Test
    void confirmedEntryAddressChangeSupersedesRequestedStatus() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), true);
        confirmAvailable(adminSession, offerId);

        // 地址变更时按第 4 节回落，请求的「核实失效」不作用于新地址：新地址尚未核对。
        HttpResponse<String> response = put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_INVALID", CHANGED_RENTAL_ENTRY, OFFER_SOURCE), adminSession);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(response.body()).path("data").path("entryStatus").asText())
                .isEqualTo("UNCONFIRMED");
        Map<String, Object> row = offerRow(offerId);
        assertThat(row.get("ENTRY_STATUS")).isEqualTo("UNCONFIRMED");
        assertThat(row.get("RENTAL_ENTRY_URL")).isEqualTo(CHANGED_RENTAL_ENTRY);
        assertThat(publicDetail(offerId).has("rentalEntryUrl")).isFalse();
    }

    @Test
    void unconfirmedEntryAppliesRequestedStatusTogetherWithNewAddress() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession);
        long gpuModelId = createGpuModel(adminSession);
        long availableOfferId = createOffer(adminSession, platformId, gpuModelId, CONFIGURATION, false);
        long invalidOfferId = createOffer(adminSession, platformId, gpuModelId, CONFIGURATION + "（备用）", false);

        // 尚未确认可用的入口补入首个地址并确认可用：不因地址变化被静默吞掉。
        assertThat(put(entryStatusPath(availableOfferId),
                entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE), adminSession).statusCode())
                .isEqualTo(200);
        assertThat(offerRow(availableOfferId).get("ENTRY_STATUS")).isEqualTo("CONFIRMED_AVAILABLE");

        // 同一状态下请求核实失效：按请求写入，地址一并更新。
        HttpResponse<String> response = put(entryStatusPath(invalidOfferId),
                entryPayload("CONFIRMED_INVALID", CHANGED_RENTAL_ENTRY, OFFER_SOURCE), adminSession);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(response.body()).path("data").path("entryStatus").asText())
                .isEqualTo("CONFIRMED_INVALID");
        Map<String, Object> row = offerRow(invalidOfferId);
        assertThat(row.get("ENTRY_STATUS")).isEqualTo("CONFIRMED_INVALID");
        assertThat(row.get("RENTAL_ENTRY_URL")).isEqualTo(CHANGED_RENTAL_ENTRY);
    }

    @Test
    void firstEntryUrlCanBeConfirmedInOneCall() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        // 06 票允许方案登记时不带入口地址；此时补入首个地址不属于「变更已核对地址」。
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), false);
        assertThat(offerRow(offerId).get("RENTAL_ENTRY_URL")).isNull();

        HttpResponse<String> response = put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE), adminSession);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(response.body()).path("data").path("entryStatus").asText())
                .isEqualTo("CONFIRMED_AVAILABLE");
        Map<String, Object> row = offerRow(offerId);
        assertThat(row.get("RENTAL_ENTRY_URL")).isEqualTo(RENTAL_ENTRY);
        assertThat(row.get("ENTRY_STATUS")).isEqualTo("CONFIRMED_AVAILABLE");
        assertThat(publicDetail(offerId).path("rentalEntryUrl").asText()).isEqualTo(RENTAL_ENTRY);
    }

    @Test
    void transitionsNotListedBySpecAreRejectedAndKeepOriginalState() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), true);

        // 尚未确认可用 → 尚未确认可用：同状态不算允许的流转。
        assertError(put(entryStatusPath(offerId),
                entryPayload("UNCONFIRMED", RENTAL_ENTRY, OFFER_SOURCE), adminSession), 409, "INVALID_TRANSITION");
        assertThat(offerRow(offerId).get("ENTRY_STATUS")).isEqualTo("UNCONFIRMED");

        confirmAvailable(adminSession, offerId);
        // 已确认可用 → 已确认可用：重复确认不在允许列表内。
        assertError(put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE), adminSession),
                409, "INVALID_TRANSITION");
        assertThat(offerRow(offerId).get("ENTRY_STATUS")).isEqualTo("CONFIRMED_AVAILABLE");

        confirmInvalid(adminSession, offerId);
        // 已确认失效 → 已确认失效：同上。
        assertError(put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_INVALID", RENTAL_ENTRY, OFFER_SOURCE), adminSession),
                409, "INVALID_TRANSITION");

        // 已确认失效 → 已确认失效：同上；更换地址同样不算流转，地址与状态都不写入。
        assertError(put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_INVALID", CHANGED_RENTAL_ENTRY, OFFER_SOURCE), adminSession),
                409, "INVALID_TRANSITION");

        Map<String, Object> row = offerRow(offerId);
        assertThat(row.get("ENTRY_STATUS")).isEqualTo("CONFIRMED_INVALID");
        assertThat(row.get("RENTAL_ENTRY_URL")).isEqualTo(RENTAL_ENTRY);
    }

    @Test
    void entryMaintenanceKeepsQuoteVerificationAndExpiryTimes() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), true);
        insertQuote(offerId);
        QuoteRow quoteBefore = quoteRow(offerId);
        JsonNode detailBefore = publicDetail(offerId);
        assertThat(detailBefore.path("latestQuote").path("status").asText()).isEqualTo("VALID");
        assertThat(detailBefore.path("latestQuote").path("verifiedAt").asText())
                .isEqualTo("2026-12-11T22:00:00Z");
        assertThat(detailBefore.path("latestQuote").path("expiresAt").asText())
                .isEqualTo("2026-12-12T22:00:00Z");

        // 核对时给出的是另一条公开页面，与方案自身的来源链接不同。
        assertThat(put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, VERIFICATION_SOURCE), adminSession)
                .statusCode()).isEqualTo(200);
        assertThat(put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_INVALID", RENTAL_ENTRY, VERIFICATION_SOURCE), adminSession)
                .statusCode()).isEqualTo(200);

        // 核验时间与到期时间逐列完全一致：入口维护不触碰报价。
        QuoteRow quoteAfter = quoteRow(offerId);
        assertThat(quoteAfter).isEqualTo(quoteBefore);
        assertThat(quoteCount(offerId)).isEqualTo(1);

        // 报价展示也保持不变：核验、到期与状态仍按原值。
        JsonNode quoteAfterDetail = publicDetail(offerId).path("latestQuote");
        assertThat(quoteAfterDetail).isEqualTo(detailBefore.path("latestQuote"));

        // 核对所用的来源链接只提供服务方与页面，不写入方案自身的来源链接。
        assertThat(offerRow(offerId).get("SOURCE_URL")).isEqualTo(OFFER_SOURCE);
    }

    @Test
    void anonymousAndNonAdminCannotUpdateEntryStatus() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), true);
        Map<String, Object> body = entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE);

        assertError(put(entryStatusPath(offerId), body, null), 401, "AUTH_REQUIRED");
        assertError(put(entryStatusPath(offerId), body, login(FoundationSeedService.DEMO_MEMBER_USERNAME)),
                403, "FORBIDDEN");
        assertError(put(entryStatusPath(offerId), body, login(FoundationSeedService.DEMO_OWNER_USERNAME)),
                403, "FORBIDDEN");
        // 门禁先于请求体校验：普通成员提交空请求体也先按 403 拒绝。
        assertError(put(entryStatusPath(offerId), null, login(FoundationSeedService.DEMO_MEMBER_USERNAME)),
                403, "FORBIDDEN");

        Map<String, Object> row = offerRow(offerId);
        assertThat(row.get("ENTRY_STATUS")).isEqualTo("UNCONFIRMED");
        assertThat(row.get("RENTAL_ENTRY_URL")).isEqualTo(RENTAL_ENTRY);
    }

    @Test
    void unknownOfferReturnsNotFoundWithoutWriting() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);

        assertError(put("/api/v1/admin/offers/999999/entry-status",
                entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE), adminSession),
                404, "OFFER_NOT_FOUND");
    }

    @Test
    void invalidStatusOrOfferIdIsRejectedAsBadRequest() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), true);

        Map<String, Object> missingStatus = entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE);
        missingStatus.remove("entryStatus");
        assertError(put(entryStatusPath(offerId), missingStatus, adminSession), 400, "INVALID_INPUT");

        assertError(put(entryStatusPath(offerId),
                entryPayload("EXPIRED", RENTAL_ENTRY, OFFER_SOURCE), adminSession), 400, "INVALID_INPUT");
        assertError(put(entryStatusPath(offerId),
                entryPayload("confirmed_available", RENTAL_ENTRY, OFFER_SOURCE), adminSession),
                400, "INVALID_INPUT");

        Map<String, Object> body = entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE);
        assertError(put("/api/v1/admin/offers/abc/entry-status", body, adminSession), 400, "INVALID_INPUT");
        assertError(put("/api/v1/admin/offers/0/entry-status", body, adminSession), 400, "INVALID_INPUT");

        assertThat(offerRow(offerId).get("ENTRY_STATUS")).isEqualTo("UNCONFIRMED");
    }

    @Test
    void invalidSourceOrEntryUrlIsRejectedWithoutWriting() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), true);

        // 来源链接为本接口必填的核对凭据：缺失或不合规都按来源问题拒绝。
        Map<String, Object> missingSource = entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, null);
        assertError(put(entryStatusPath(offerId), missingSource, adminSession), 422, "INVALID_SOURCE");

        for (String invalidSource : List.of(
                "ftp://www.qingcloud.com/products/gpu-cloud/h100-8/",
                "/products/gpu-cloud/h100-8/",
                "www.qingcloud.com/products/gpu-cloud/h100-8/",
                " " + OFFER_SOURCE,
                OFFER_SOURCE + " ")) {
            assertError(put(entryStatusPath(offerId),
                    entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, invalidSource), adminSession),
                    422, "INVALID_SOURCE");
        }

        // 官方租赁入口提供了就必须是合规的公开页面地址。
        for (String invalidEntry : List.of("javascript:alert(1)", "   ", "https://")) {
            assertError(put(entryStatusPath(offerId),
                    entryPayload("CONFIRMED_AVAILABLE", invalidEntry, OFFER_SOURCE), adminSession),
                    422, "INVALID_SOURCE");
        }

        Map<String, Object> row = offerRow(offerId);
        assertThat(row.get("ENTRY_STATUS")).isEqualTo("UNCONFIRMED");
        assertThat(row.get("RENTAL_ENTRY_URL")).isEqualTo(RENTAL_ENTRY);
    }

    @Test
    void confirmingEntryWithoutAnyAddressIsRejected() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession), createGpuModel(adminSession), false);

        // 库内与请求都没有地址：没有可打开的入口，确认可用被拒绝且不写库。
        HttpResponse<String> response = put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_AVAILABLE", null, OFFER_SOURCE), adminSession);

        assertError(response, 422, "INVALID_SOURCE");
        Map<String, Object> row = offerRow(offerId);
        assertThat(row.get("ENTRY_STATUS")).isEqualTo("UNCONFIRMED");
        assertThat(row.get("RENTAL_ENTRY_URL")).isNull();

        // 核实失效只是关闭入口，规格 2.3 不要求入口地址：无地址也可直接标记失效。
        HttpResponse<String> invalidated = put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_INVALID", null, OFFER_SOURCE), adminSession);

        assertThat(invalidated.statusCode()).isEqualTo(200);
        assertThat(offerRow(offerId).get("ENTRY_STATUS")).isEqualTo("CONFIRMED_INVALID");
        assertThat(offerRow(offerId).get("RENTAL_ENTRY_URL")).isNull();
        JsonNode detail = publicDetail(offerId);
        assertThat(detail.path("entryStatus").asText()).isEqualTo("CONFIRMED_INVALID");
        assertThat(detail.has("rentalEntryUrl")).isFalse();
    }

    private void confirmAvailable(String sessionId, long offerId) throws Exception {
        HttpResponse<String> response = put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_AVAILABLE", RENTAL_ENTRY, OFFER_SOURCE), sessionId);
        assertThat(response.statusCode()).as("准备数据应能确认入口可用").isEqualTo(200);
    }

    private void confirmInvalid(String sessionId, long offerId) throws Exception {
        HttpResponse<String> response = put(entryStatusPath(offerId),
                entryPayload("CONFIRMED_INVALID", RENTAL_ENTRY, OFFER_SOURCE), sessionId);
        assertThat(response.statusCode()).as("准备数据应能核实入口失效").isEqualTo(200);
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

    private long createOffer(String sessionId, long platformId, long gpuModelId, boolean withEntryUrl)
            throws Exception {
        return createOffer(sessionId, platformId, gpuModelId, CONFIGURATION, withEntryUrl);
    }

    private long createOffer(String sessionId, long platformId, long gpuModelId, String configuration,
            boolean withEntryUrl) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("platformId", platformId);
        body.put("gpuModelId", gpuModelId);
        body.put("gpuCount", 8);
        body.put("configuration", configuration);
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

    private void insertQuote(long offerId) {
        jdbcTemplate.update("""
                INSERT INTO reference_quote (offer_id, source_url, currency, billing_mode, unit_price,
                                             fixed_fee, billing_quantity, mandatory_fee, verified_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                offerId, "https://www.qingcloud.com/products/gpu-cloud/h100-8/#pricing", "CNY", "PER_GPU_HOUR",
                new BigDecimal("21.50"), new BigDecimal("30.00"), new BigDecimal("8.0000"),
                new BigDecimal("5.00"), Timestamp.from(NOW.minus(Duration.ofHours(2))),
                Timestamp.from(NOW.plus(Duration.ofHours(22))));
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

    private Map<String, Object> offerRow(long offerId) {
        return jdbcTemplate.queryForMap("""
                SELECT platform_id, gpu_model_id, gpu_count, configuration,
                       source_url, rental_entry_url, entry_status
                FROM offer WHERE id = ?
                """, offerId);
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
