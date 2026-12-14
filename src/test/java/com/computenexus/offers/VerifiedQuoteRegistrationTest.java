package com.computenexus.offers;

import com.computenexus.common.ClockProvider;
import com.computenexus.service.FoundationSeedService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * 参考报价登记与公开查询验收，覆盖重复登记、冲突、到期和历史分页。
 *
 * <p>接缝是报价登记 HTTP 接口：库内结果一律用独立 SQL 回查，不从接口响应推断，
 * 以分别验证「写入的值」与「返回的值」。第三方平台、GPU 型号与方案经 03、04、06 票的
 * 真实管理接口建立，身份来自 foundation/06 的真实种子与真实登录会话。
 *
 * <p>验收口径：首次登记返回 201 并保存来源链接、核验时间、币种与计费明细，到期时间按登记时
 * 适用的平台报价有效期从核验时间起算；相同方案、核验时间及内容原样重复返回 200 与已有记录；
 * 相同时间但内容不同、或较早核验的报价试图覆盖最新记录时拒绝，且当前记录保持原值。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class VerifiedQuoteRegistrationTest {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "verified-quote-" + UUID.randomUUID();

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

    private static final String QUOTE_SOURCE = "https://www.qingcloud.com/pricing/gpu/h100-8/";

    private static final String CURRENCY = "CNY";

    private static final String BILLING_MODE = "按卡每小时";

    /** 真实核验时间取固定时刻，使到期时间可独立算出。 */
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
    void firstRegistrationSavesVerifiedQuoteAndComputesDefaultExpiry() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, null), createGpuModel(adminSession));

        HttpResponse<String> response = post(quotePath(offerId), payload(VERIFIED_AT, fullBillingDetail()),
                adminSession);

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");

        JsonNode data = body.path("data");
        long quoteId = data.path("quoteId").asLong();
        assertThat(quoteId).isPositive();
        assertThat(data.path("offerId").asLong()).isEqualTo(offerId);
        assertThat(data.path("sourceUrl").asText()).isEqualTo(QUOTE_SOURCE);
        assertThat(data.path("currency").asText()).isEqualTo(CURRENCY);
        assertThat(data.path("billingMode").asText()).isEqualTo(BILLING_MODE);
        assertThat(data.path("unitPrice").decimalValue()).isEqualByComparingTo("9.90");
        assertThat(data.path("fixedFee").decimalValue()).isEqualByComparingTo("120.00");
        assertThat(data.path("billingQuantity").decimalValue()).isEqualByComparingTo("8");
        assertThat(data.path("mandatoryFee").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(Instant.parse(data.path("verifiedAt").asText())).isEqualTo(VERIFIED_AT);
        // 平台未单独配置有效期时取规格第 5 节的默认 24 小时，从核验时间起算。
        assertThat(Instant.parse(data.path("expiresAt").asText()))
                .isEqualTo(VERIFIED_AT.plus(24, ChronoUnit.HOURS));

        // 库内回查：来源、币种、计费明细、核验时间与到期时间都被保存。
        Map<String, Object> row = quoteRow(quoteId);
        assertThat(((Number) row.get("OFFER_ID")).longValue()).isEqualTo(offerId);
        assertThat(row.get("SOURCE_URL")).isEqualTo(QUOTE_SOURCE);
        assertThat(row.get("CURRENCY")).isEqualTo(CURRENCY);
        assertThat(row.get("BILLING_MODE")).isEqualTo(BILLING_MODE);
        assertThat((BigDecimal) row.get("UNIT_PRICE")).isEqualByComparingTo("9.90");
        assertThat((BigDecimal) row.get("FIXED_FEE")).isEqualByComparingTo("120.00");
        assertThat((BigDecimal) row.get("BILLING_QUANTITY")).isEqualByComparingTo("8");
        assertThat((BigDecimal) row.get("MANDATORY_FEE")).isEqualByComparingTo("30.00");
        assertThat(((Timestamp) row.get("VERIFIED_AT")).toInstant()).isEqualTo(VERIFIED_AT);
        assertThat(((Timestamp) row.get("EXPIRES_AT")).toInstant())
                .isEqualTo(VERIFIED_AT.plus(24, ChronoUnit.HOURS));
        assertThat(quoteCount(offerId)).isEqualTo(1);
    }

    @Test
    void registeredQuoteExpiresAtItsStoredBoundaryAcrossPublicViews() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, null), createGpuModel(adminSession));
        registerQuote(adminSession, offerId, VERIFIED_AT, fullBillingDetail());
        Instant expiresAt = VERIFIED_AT.plus(24, ChronoUnit.HOURS);
        String offerPath = "/api/v1/offers/" + offerId;

        when(clockProvider.now()).thenReturn(expiresAt.minusNanos(1));
        JsonNode validQuote = assertPublicQuoteStatus(offerPath, offerId, "VALID");
        assertThat(validQuote.path("sourceUrl").asText()).isEqualTo(QUOTE_SOURCE);
        assertThat(validQuote.path("currency").asText()).isEqualTo(CURRENCY);
        assertThat(validQuote.path("billingMode").asText()).isEqualTo(BILLING_MODE);
        assertThat(validQuote.path("unitPrice").decimalValue()).isEqualByComparingTo("9.90");
        assertThat(validQuote.path("fixedFee").decimalValue()).isEqualByComparingTo("120.00");
        assertThat(validQuote.path("billingQuantity").decimalValue()).isEqualByComparingTo("8");
        assertThat(validQuote.path("mandatoryFee").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(validQuote.path("verifiedAt").asText()).isEqualTo(VERIFIED_AT.toString());
        assertThat(validQuote.path("expiresAt").asText()).isEqualTo(expiresAt.toString());

        when(clockProvider.now()).thenReturn(expiresAt);
        JsonNode historicalQuote = assertPublicQuoteStatus(offerPath, offerId, "HISTORICAL");
        assertThat(historicalQuote).isEqualTo(validQuote.<ObjectNode>deepCopy().put("status", "HISTORICAL"));

        when(clockProvider.now()).thenReturn(expiresAt.plusSeconds(1));
        assertThat(assertPublicQuoteStatus(offerPath, offerId, "HISTORICAL")).isEqualTo(historicalQuote);
    }

    @Test
    void quoteHistoryPagesByVerificationTimeAndUsesEachRegisteredExpiry() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, 48), createGpuModel(adminSession));
        registerQuote(adminSession, offerId, VERIFIED_AT, fullBillingDetail());
        Instant latestVerifiedAt = VERIFIED_AT.plus(25, ChronoUnit.HOURS);
        registerQuote(adminSession, offerId, latestVerifiedAt, fullBillingDetail());
        when(clockProvider.now()).thenReturn(VERIFIED_AT.plus(50, ChronoUnit.HOURS));

        String quotesPath = "/api/v1/offers/" + offerId + "/quotes";
        JsonNode firstPage = getData(quotesPath + "?pageSize=1");
        assertThat(firstPage.path("page").asInt()).isEqualTo(1);
        assertThat(firstPage.path("pageSize").asInt()).isEqualTo(1);
        assertThat(firstPage.path("totalItems").asLong()).isEqualTo(2);
        assertThat(firstPage.path("totalPages").asInt()).isEqualTo(2);
        assertThat(firstPage.path("items")).hasSize(1);
        JsonNode newer = firstPage.path("items").get(0);
        assertThat(newer.path("status").asText()).isEqualTo("VALID");
        assertThat(newer.path("verifiedAt").asText()).isEqualTo(latestVerifiedAt.toString());
        assertThat(newer.path("expiresAt").asText()).isEqualTo(latestVerifiedAt.plus(48, ChronoUnit.HOURS).toString());

        JsonNode secondPage = getData(quotesPath + "?page=2&pageSize=1");
        assertThat(secondPage.path("page").asInt()).isEqualTo(2);
        assertThat(secondPage.path("items")).hasSize(1);
        JsonNode older = secondPage.path("items").get(0);
        assertThat(older.path("status").asText()).isEqualTo("HISTORICAL");
        assertThat(older.path("verifiedAt").asText()).isEqualTo(VERIFIED_AT.toString());
        assertThat(older.path("expiresAt").asText()).isEqualTo(VERIFIED_AT.plus(48, ChronoUnit.HOURS).toString());
    }

    @Test
    void offerWithoutRegisteredQuotesRemainsPendingWithEmptyHistory() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, null), createGpuModel(adminSession));
        when(clockProvider.now()).thenReturn(VERIFIED_AT);
        String offerPath = "/api/v1/offers/" + offerId;

        JsonNode page = getData(offerPath + "/quotes");
        assertThat(page.path("items").isArray()).isTrue();
        assertThat(page.path("items")).isEmpty();
        assertThat(page.path("page").asInt()).isEqualTo(1);
        assertThat(page.path("pageSize").asInt()).isEqualTo(20);
        assertThat(page.path("totalItems").asLong()).isZero();
        assertThat(page.path("totalPages").asInt()).isZero();

        JsonNode latestQuote = getData(offerPath).path("latestQuote");
        assertThat(latestQuote.path("status").asText()).isEqualTo("PENDING_VERIFICATION");
        assertThat(latestQuote.has("unitPrice")).isFalse();
        JsonNode listItem = getData("/api/v1/offers").path("items").get(0);
        assertThat(listItem.path("offerId").asLong()).isEqualTo(offerId);
        assertThat(listItem.path("quoteStatus").asText()).isEqualTo("PENDING_VERIFICATION");
        assertThat(listItem.has("quoteVerifiedAt")).isFalse();

        assertError(get(offerPath + "/quotes?page=0"), 400, "INVALID_INPUT");
        assertError(get(offerPath + "/quotes?pageSize=101"), 400, "INVALID_INPUT");
        assertError(get("/api/v1/offers/invalid/quotes"), 400, "INVALID_INPUT");
        assertError(get("/api/v1/offers/" + Long.MAX_VALUE + "/quotes"), 404, "OFFER_NOT_FOUND");
    }

    @Test
    void identicalRepeatReturnsExistingQuoteWith200() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, null), createGpuModel(adminSession));
        long quoteId = registerQuote(adminSession, offerId, VERIFIED_AT, fullBillingDetail());
        Map<String, Object> before = quoteRow(quoteId);

        HttpResponse<String> repeat = post(quotePath(offerId), payload(VERIFIED_AT, fullBillingDetail()),
                adminSession);

        // 原样重复登记不是新建：返回 200 与已有报价，编号、核验时间与到期时间都不变。
        assertThat(repeat.statusCode()).isEqualTo(200);
        JsonNode data = objectMapper.readTree(repeat.body()).path("data");
        assertThat(data.path("quoteId").asLong()).isEqualTo(quoteId);
        assertThat(Instant.parse(data.path("verifiedAt").asText())).isEqualTo(VERIFIED_AT);
        assertThat(Instant.parse(data.path("expiresAt").asText()))
                .isEqualTo(VERIFIED_AT.plus(24, ChronoUnit.HOURS));
        assertThat(quoteCount(offerId)).isEqualTo(1);
        assertThat(quoteRow(quoteId)).isEqualTo(before);

        // 金额按数值比较：9.90 与 9.9 是同一单价，仍属原样重复登记。
        Map<String, Object> sameNumbers = fullBillingDetail();
        sameNumbers.put("unitPrice", new BigDecimal("9.9"));
        sameNumbers.put("billingQuantity", new BigDecimal("8.0000"));
        HttpResponse<String> numericallyEqual = post(quotePath(offerId), payload(VERIFIED_AT, sameNumbers),
                adminSession);
        assertThat(numericallyEqual.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(numericallyEqual.body()).path("data").path("quoteId").asLong())
                .isEqualTo(quoteId);
        assertThat(quoteCount(offerId)).isEqualTo(1);
    }

    @Test
    void sameVerificationTimeWithDifferentContentIsRejectedAndKeepsCurrentQuote() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, null), createGpuModel(adminSession));
        long quoteId = registerQuote(adminSession, offerId, VERIFIED_AT, fullBillingDetail());
        Map<String, Object> before = quoteRow(quoteId);

        Map<String, Object> otherPrice = fullBillingDetail();
        otherPrice.put("unitPrice", new BigDecimal("10.90"));
        assertError(post(quotePath(offerId), payload(VERIFIED_AT, otherPrice), adminSession),
                409, "QUOTE_CONFLICT");

        // 币种不同同样属于内容冲突。
        Map<String, Object> otherCurrency = payload(VERIFIED_AT, fullBillingDetail());
        otherCurrency.put("currency", "USD");
        assertError(post(quotePath(offerId), otherCurrency, adminSession), 422, "INVALID_QUOTE");

        // 缺省与给值的差异也算内容不同：原记录缺必收项，这次补上必收项。
        Map<String, Object> withMandatoryFee = fullBillingDetail();
        withMandatoryFee.put("mandatoryFee", new BigDecimal("31.00"));
        assertError(post(quotePath(offerId), payload(VERIFIED_AT, withMandatoryFee), adminSession),
                409, "QUOTE_CONFLICT");

        // 拒绝后当前记录保持原值：编号、内容、核验时间与到期时间都不变。
        assertThat(quoteCount(offerId)).isEqualTo(1);
        assertThat(quoteRow(quoteId)).isEqualTo(before);
    }

    @Test
    void earlierVerificationTimeCannotOverwriteLatestQuote() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, null), createGpuModel(adminSession));
        long quoteId = registerQuote(adminSession, offerId, VERIFIED_AT, fullBillingDetail());
        Map<String, Object> before = quoteRow(quoteId);

        Map<String, Object> otherPrice = fullBillingDetail();
        otherPrice.put("unitPrice", new BigDecimal("11.50"));
        assertError(post(quotePath(offerId), payload(VERIFIED_AT.minus(1, ChronoUnit.HOURS), otherPrice),
                adminSession), 409, "QUOTE_CONFLICT");

        // 较早时间点的原样内容同样不写：规格 2.2 只允许以更晚的核验时间更新最新报价。
        assertError(post(quotePath(offerId), payload(VERIFIED_AT.minus(1, ChronoUnit.HOURS), fullBillingDetail()),
                adminSession), 409, "QUOTE_CONFLICT");

        assertThat(quoteCount(offerId)).isEqualTo(1);
        assertThat(quoteRow(quoteId)).isEqualTo(before);
    }

    @Test
    void laterVerificationTimeBecomesNewLatestQuote() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, null), createGpuModel(adminSession));
        long firstQuoteId = registerQuote(adminSession, offerId, VERIFIED_AT, fullBillingDetail());
        Instant laterVerifiedAt = VERIFIED_AT.plus(3, ChronoUnit.HOURS);

        Map<String, Object> newPrice = fullBillingDetail();
        newPrice.put("unitPrice", new BigDecimal("12.50"));
        long secondQuoteId = registerQuote(adminSession, offerId, laterVerifiedAt, newPrice);

        assertThat(secondQuoteId).isNotEqualTo(firstQuoteId);
        assertThat(quoteCount(offerId)).isEqualTo(2);
        assertThat(((Timestamp) quoteRow(secondQuoteId).get("VERIFIED_AT")).toInstant())
                .isEqualTo(laterVerifiedAt);
        assertThat(((Timestamp) quoteRow(secondQuoteId).get("EXPIRES_AT")).toInstant())
                .isEqualTo(laterVerifiedAt.plus(24, ChronoUnit.HOURS));
        // 首次登记的报价保留原值，不改写、不删除：历史可回查。
        assertThat(((Timestamp) quoteRow(firstQuoteId).get("VERIFIED_AT")).toInstant()).isEqualTo(VERIFIED_AT);
    }

    @Test
    void expiryFollowsPlatformQuoteWindowAtRegistrationTime() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long platformId = createPlatform(adminSession, 6);
        long offerId = createOffer(adminSession, platformId, createGpuModel(adminSession));

        HttpResponse<String> response = post(quotePath(offerId), payload(VERIFIED_AT, fullBillingDetail()),
                adminSession);

        assertThat(response.statusCode()).isEqualTo(201);
        Instant expectedExpiry = VERIFIED_AT.plus(6, ChronoUnit.HOURS);
        assertThat(Instant.parse(objectMapper.readTree(response.body()).path("data").path("expiresAt").asText()))
                .isEqualTo(expectedExpiry);
        long quoteId = objectMapper.readTree(response.body()).path("data").path("quoteId").asLong();
        assertThat(((Timestamp) quoteRow(quoteId).get("EXPIRES_AT")).toInstant()).isEqualTo(expectedExpiry);
    }

    @Test
    void unknownBillingItemsStayMissing() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, null), createGpuModel(adminSession));

        Map<String, Object> minimalDetail = new HashMap<>();
        minimalDetail.put("billingMode", BILLING_MODE);
        minimalDetail.put("unitPrice", new BigDecimal("9.90"));
        HttpResponse<String> response = post(quotePath(offerId), payload(VERIFIED_AT, minimalDetail), adminSession);

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode data = objectMapper.readTree(response.body()).path("data");
        // 未知项保持缺失：既不返回 null 字段，也不补 0。
        assertThat(data.has("fixedFee")).isFalse();
        assertThat(data.has("billingQuantity")).isFalse();
        assertThat(data.has("mandatoryFee")).isFalse();

        long quoteId = data.path("quoteId").asLong();
        Map<String, Object> row = quoteRow(quoteId);
        assertThat(row.get("FIXED_FEE")).isNull();
        assertThat(row.get("BILLING_QUANTITY")).isNull();
        assertThat(row.get("MANDATORY_FEE")).isNull();

        // 缺失与 0 不是同一内容：补一个 0 元必收项属于内容冲突，而不是重复登记。
        Map<String, Object> zeroMandatoryFee = new HashMap<>(minimalDetail);
        zeroMandatoryFee.put("mandatoryFee", BigDecimal.ZERO);
        assertError(post(quotePath(offerId), payload(VERIFIED_AT, zeroMandatoryFee), adminSession),
                409, "QUOTE_CONFLICT");
        assertThat(quoteRow(quoteId)).isEqualTo(row);
    }

    @Test
    void nonAdminCannotRegisterQuote() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, null), createGpuModel(adminSession));
        Map<String, Object> body = payload(VERIFIED_AT, fullBillingDetail());

        assertError(post(quotePath(offerId), body, null), 401, "AUTH_REQUIRED");
        assertError(post(quotePath(offerId), body, login(FoundationSeedService.DEMO_MEMBER_USERNAME)),
                403, "FORBIDDEN");
        assertError(post(quotePath(offerId), body, login(FoundationSeedService.DEMO_OWNER_USERNAME)),
                403, "FORBIDDEN");

        // 门禁先于请求体校验：非管理员提交缺核验时间的请求也先按 403 拒绝。
        assertError(post(quotePath(offerId), payload(null, fullBillingDetail()),
                login(FoundationSeedService.DEMO_MEMBER_USERNAME)), 403, "FORBIDDEN");

        assertThat(quoteCount(offerId)).isZero();
    }

    @Test
    void unknownOfferOrInvalidOfferIdIsRejected() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        Map<String, Object> body = payload(VERIFIED_AT, fullBillingDetail());

        assertError(post(quotePath(999999L), body, adminSession), 404, "OFFER_NOT_FOUND");
        assertError(post(OFFERS_PATH + "/abc/quotes", body, adminSession), 400, "INVALID_INPUT");
        assertError(post(OFFERS_PATH + "/0/quotes", body, adminSession), 400, "INVALID_INPUT");
    }

    @Test
    void invalidSourceAndInvalidQuoteAreRejectedWithoutWriting() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, null), createGpuModel(adminSession));

        // 来源链接不合规按来源问题拒绝，与报价内容校验分开。
        for (String invalidSource : List.of(
                "ftp://www.qingcloud.com/pricing/gpu/h100-8/",
                "/pricing/gpu/h100-8/",
                "www.qingcloud.com/pricing/gpu/h100-8/",
                " " + QUOTE_SOURCE)) {
            Map<String, Object> body = payload(VERIFIED_AT, fullBillingDetail());
            body.put("sourceUrl", invalidSource);
            assertError(post(quotePath(offerId), body, adminSession), 422, "INVALID_SOURCE");
        }

        Map<String, Object> missingSource = payload(VERIFIED_AT, fullBillingDetail());
        missingSource.remove("sourceUrl");
        assertError(post(quotePath(offerId), missingSource, adminSession), 422, "INVALID_SOURCE");

        // 缺少或无法解析的真实核验时间：报价不成立。
        assertError(post(quotePath(offerId), payload(null, fullBillingDetail()), adminSession),
                422, "INVALID_QUOTE");
        assertError(post(quotePath(offerId), payloadOf("2026-12-12 04:00:00", CURRENCY), adminSession),
                422, "INVALID_QUOTE");

        // 币种缺失、超列宽，计费方式与计费单价缺失：报价不成立。
        assertError(post(quotePath(offerId), payloadOf(null, CURRENCY), adminSession),
                422, "INVALID_QUOTE");
        assertError(post(quotePath(offerId), payloadOf(VERIFIED_AT.toString(), "CNYCNYCNY"), adminSession),
                422, "INVALID_QUOTE");
        Map<String, Object> missingBillingMode = fullBillingDetail();
        missingBillingMode.remove("billingMode");
        assertError(post(quotePath(offerId), payload(VERIFIED_AT, missingBillingMode), adminSession),
                422, "INVALID_QUOTE");
        Map<String, Object> missingUnitPrice = fullBillingDetail();
        missingUnitPrice.remove("unitPrice");
        assertError(post(quotePath(offerId), payload(VERIFIED_AT, missingUnitPrice), adminSession),
                422, "INVALID_QUOTE");

        // 负数与超出列宽的数值一律拒绝，不交给数据库静默处理。
        Map<String, Object> negativePrice = fullBillingDetail();
        negativePrice.put("unitPrice", new BigDecimal("-1.00"));
        assertError(post(quotePath(offerId), payload(VERIFIED_AT, negativePrice), adminSession),
                422, "INVALID_QUOTE");
        Map<String, Object> tooManyDecimals = fullBillingDetail();
        tooManyDecimals.put("unitPrice", new BigDecimal("9.999"));
        assertError(post(quotePath(offerId), payload(VERIFIED_AT, tooManyDecimals), adminSession),
                422, "INVALID_QUOTE");
        Map<String, Object> tooLarge = fullBillingDetail();
        tooLarge.put("fixedFee", new BigDecimal("12345678901.00"));
        assertError(post(quotePath(offerId), payload(VERIFIED_AT, tooLarge), adminSession),
                422, "INVALID_QUOTE");
        Map<String, Object> quantityDecimals = fullBillingDetail();
        quantityDecimals.put("billingQuantity", new BigDecimal("8.00001"));
        assertError(post(quotePath(offerId), payload(VERIFIED_AT, quantityDecimals), adminSession),
                422, "INVALID_QUOTE");

        assertThat(quoteCount(offerId)).isZero();
    }

    @Test
    void emptyRequestBodyIsRejectedAsBadRequest() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long offerId = createOffer(adminSession, createPlatform(adminSession, null), createGpuModel(adminSession));

        HttpRequest request = HttpRequest.newBuilder(URI.create(url(quotePath(offerId))))
                .header("Content-Type", "application/json")
                .header("Cookie", "JSESSIONID=" + adminSession)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        assertError(response, 400, "INVALID_INPUT");
        assertThat(quoteCount(offerId)).isZero();
    }

    private Map<String, Object> payloadOf(String verifiedAt, String currency) {
        Map<String, Object> body = payload(null, fullBillingDetail());
        body.put("currency", currency);
        if (verifiedAt != null) {
            body.put("verifiedAt", verifiedAt);
        }
        return body;
    }

    private long registerQuote(String sessionId, long offerId, Instant verifiedAt,
                               Map<String, Object> billingDetail) throws Exception {
        HttpResponse<String> response = post(quotePath(offerId), payload(verifiedAt, billingDetail), sessionId);
        assertThat(response.statusCode()).as("准备数据应登记报价成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("quoteId").asLong();
    }

    private String quotePath(long offerId) {
        return OFFERS_PATH + "/" + offerId + "/quotes";
    }

    private Map<String, Object> fullBillingDetail() {
        Map<String, Object> detail = new HashMap<>();
        detail.put("billingMode", BILLING_MODE);
        detail.put("unitPrice", new BigDecimal("9.90"));
        detail.put("fixedFee", new BigDecimal("120.00"));
        detail.put("billingQuantity", new BigDecimal("8"));
        detail.put("mandatoryFee", new BigDecimal("30.00"));
        return detail;
    }

    private Map<String, Object> payload(Instant verifiedAt, Map<String, Object> billingDetail) {
        Map<String, Object> body = new HashMap<>();
        body.put("sourceUrl", QUOTE_SOURCE);
        body.put("currency", CURRENCY);
        if (verifiedAt != null) {
            body.put("verifiedAt", verifiedAt.toString());
        }
        body.putAll(billingDetail);
        return body;
    }

    private long createPlatform(String sessionId, Integer quoteValidityHours) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", PLATFORM_NAME);
        body.put("mainlandChinaVerified", true);
        body.put("sourceUrl", PLATFORM_SOURCE);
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
        body.put("rentalEntryUrl", RENTAL_ENTRY);
        HttpResponse<String> response = post(OFFERS_PATH, body, sessionId);
        assertThat(response.statusCode()).as("准备数据应创建方案成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("offerId").asLong();
    }

    private Map<String, Object> quoteRow(long quoteId) {
        return jdbcTemplate.queryForMap("""
                SELECT offer_id, source_url, currency, billing_mode, unit_price, fixed_fee,
                       billing_quantity, mandatory_fee, verified_at, expires_at
                FROM reference_quote WHERE id = ?
                """, quoteId);
    }

    private long quoteCount(long offerId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reference_quote WHERE offer_id = ?", Long.class, offerId);
        return count == null ? 0L : count;
    }

    private JsonNode assertPublicQuoteStatus(String offerPath, long offerId, String status) throws Exception {
        JsonNode quotes = getData(offerPath + "/quotes").path("items");
        assertThat(quotes).hasSize(1);
        JsonNode quote = quotes.get(0);
        assertThat(quote.path("status").asText()).isEqualTo(status);
        assertThat(getData(offerPath).path("latestQuote")).isEqualTo(quote);
        JsonNode listItem = getData("/api/v1/offers").path("items").get(0);
        assertThat(listItem.path("offerId").asLong()).isEqualTo(offerId);
        assertThat(listItem.path("quoteStatus").asText()).isEqualTo(status);
        assertThat(listItem.path("quoteVerifiedAt")).isEqualTo(quote.path("verifiedAt"));
        return quote;
    }

    private JsonNode getData(String path) throws Exception {
        HttpResponse<String> response = get(path);
        assertThat(response.statusCode()).as("GET %s", path).isEqualTo(200);
        return objectMapper.readTree(response.body()).path("data");
    }

    private HttpResponse<String> get(String path) throws Exception {
        return httpClient.send(HttpRequest.newBuilder(URI.create(url(path))).GET().build(),
                HttpResponse.BodyHandlers.ofString());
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
