package com.computenexus.recommendations;

import com.computenexus.support.AccountSessionFixture;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 03 票验收：在满足必须条件的候选中按用户排序偏好稳定返回结果（POST/GET
 * /api/v1/recommendation-requests）。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，全部请求走真实 HTTP；身份来自真实注册
 * 与登录；方案、报价与入口状态直接写入迁移后的表，报价核验时间按运行时刻派生。
 *
 * <p>本票确认口径（用户已确认）：
 * <ul>
 *   <li>排序偏好沿用 01 票夹具结构：数组按用户给出的优先顺序逐项比较，支持
 *       {@code GPU_MODEL}（优先型号）与 {@code LOWEST_TOTAL_COST}（较低预计总费用）；</li>
 *   <li>GPU_MODEL 与方案 GPU 型号名按去首尾空白后的精确相等匹配（用户确认），
 *       「RTX 4090 D」不因前缀相同而归入「RTX 4090」优先组；</li>
 *   <li>费用偏好只在同币种内比较，异币种候选不参与同一名次比较，也不被直接比价；
 *       同序位（各项偏好与费用全部并列）按方案编号升序稳定排列；</li>
 *   <li>排序不改变 02 票的候选资格与用户条件：进入结果的方案集合不变，只调整顺序；</li>
 *   <li>未知偏好类型或结构不合法一律 400 INVALID_INPUT（用户确认），不静默忽略。</li>
 * </ul>
 *
 * <p>排序逻辑提取为可复用组件，发起选型与 04 票补答后的重新筛选共用同一实现；
 * 追问补答入口尚未实现（04 票未开工），其 HTTP 验收随 04 票落地。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SortPreferenceOrderTest {

    private static final String REQUESTER_USERNAME = "sort-requester";

    private static final String PATH = "/api/v1/recommendation-requests";

    private static final String CONFIG = "2 x GPU / 32 vCPU / 128GB / 1TB NVMe";

    /** 时长固定 10 小时、卡数固定 2 卡、固定费用与必收项为 0：预计总费用 = 单价 × 2 × 10。 */
    private static final int GPU_COUNT = 2;

    private static final String DURATION_HOURS = "10";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private AccountSessionFixture accounts;

    private int sequence;

    @BeforeEach
    void prepareAccounts() throws Exception {
        cleanTables();
        accounts = new AccountSessionFixture(port, objectMapper);
        accounts.register(REQUESTER_USERNAME);
    }

    @AfterEach
    void cleanTables() {
        // 共享 H2 内存库在测试类之间保留数据：按外键方向先清明细表。
        jdbcTemplate.update("DELETE FROM recommendation_result");
        jdbcTemplate.update("DELETE FROM recommendation_request");
        jdbcTemplate.update("DELETE FROM reference_quote");
        jdbcTemplate.update("DELETE FROM offer");
        jdbcTemplate.update("DELETE FROM gpu_model");
        jdbcTemplate.update("DELETE FROM platform");
        jdbcTemplate.update("DELETE FROM account");
    }

    @Test
    void preferenceOrderDeterminesResultSequenceAndReadsBackInSameOrder() throws Exception {
        // 三条同币种候选：插入编号顺序为 preferred220 < other200 < preferred230。
        OfferRow preferred220 = insertOffer("NVIDIA RTX 4090", "11.00", "CNY");
        OfferRow other200 = insertOffer("NVIDIA RTX 4080", "10.00", "CNY");
        OfferRow preferred230 = insertOffer("NVIDIA RTX 4090", "11.50", "CNY");
        String session = accounts.login(REQUESTER_USERNAME);

        // 顺序一：先优先型号、再低费用 → 优先组在前（组内按费用升序），非优先组殿后。
        String modelFirst = preferences("""
                [{"type":"GPU_MODEL","value":"NVIDIA RTX 4090"},{"type":"LOWEST_TOTAL_COST"}]""");
        JsonNode modelFirstData = dataOf(post(modelFirst, session));
        assertThat(modelFirstData.path("status").asText()).isEqualTo("MATCHED");
        assertThat(modelFirstData.path("recommendationResults"))
                .extracting(node -> node.path("offerId").asLong())
                .containsExactly(preferred220.id(), preferred230.id(), other200.id());

        // 顺序二：先低费用、再优先型号 → 费用主导全局顺序，型号只在费用并列时起作用。
        String costFirst = preferences("""
                [{"type":"LOWEST_TOTAL_COST"},{"type":"GPU_MODEL","value":"NVIDIA RTX 4090"}]""");
        JsonNode costFirstData = dataOf(post(costFirst, session));
        assertThat(costFirstData.path("recommendationResults"))
                .extracting(node -> node.path("offerId").asLong())
                .containsExactly(other200.id(), preferred220.id(), preferred230.id());

        // 两条偏好顺序产生了可预期的不同结果，且候选资格不变：同三条方案都在结果中。
        assertThat(modelFirstData.path("recommendationResults")).hasSize(3);
        assertThat(costFirstData.path("recommendationResults")).hasSize(3);

        // 本人详情回查：与发起响应按完全相同的偏好顺序返回。
        long requestId = modelFirstData.path("requestId").asLong();
        JsonNode readBack = readDetail(requestId, session);
        assertThat(readBack.path("recommendationResults"))
                .extracting(node -> node.path("offerId").asLong())
                .containsExactly(preferred220.id(), preferred230.id(), other200.id());
    }

    @Test
    void crossCurrencyCandidatesAreNeverDirectlyPriceCompared() throws Exception {
        // 非人民币报价名义金额更低（4.00 HKD），但预算币种为 CNY：不进入预算内推荐，
        // 更不得与人民币候选出现在同一名次序列里被直接比价。
        insertOffer("NVIDIA RTX 4080", "0.20", "HKD");
        OfferRow cnyCheap = insertOffer("NVIDIA RTX 4080", "10.00", "CNY");
        OfferRow cnyExpensive = insertOffer("NVIDIA RTX 4090", "11.00", "CNY");

        String costFirst = preferences("""
                [{"type":"LOWEST_TOTAL_COST"},{"type":"GPU_MODEL","value":"NVIDIA RTX 4090"}]""");
        JsonNode data = dataOf(post(costFirst, accounts.login(REQUESTER_USERNAME)));

        assertThat(data.path("status").asText()).isEqualTo("MATCHED");
        JsonNode results = data.path("recommendationResults");
        // 只有同币种候选参与费用排序：人民币候选按费用升序，非人民币候选被排除在序列之外。
        assertThat(results)
                .extracting(node -> node.path("offerId").asLong())
                .containsExactly(cnyCheap.id(), cnyExpensive.id());
        assertThat(results)
                .extracting(node -> node.path("currency").asText())
                .containsOnly("CNY");
        // 候选资格沿用 02 票口径：非人民币候选不是被「排序」排除，而是本就不满足同币种预算资格。
        assertThat(results)
                .extracting(node -> node.path("estimatedTotalCost").decimalValue())
                .satisfies(costs -> assertThat(costs).isSortedAccordingTo(BigDecimal::compareTo));
    }

    @Test
    void equalCostCandidatesBreakTiesByOfferIdStablyAcrossRequests() throws Exception {
        // 两条费用完全并列的候选：同序位按方案编号升序，重复请求与详情回查顺序一致。
        OfferRow first = insertOffer("NVIDIA RTX 4090", "10.00", "CNY");
        OfferRow second = insertOffer("NVIDIA RTX 4080", "10.00", "CNY");
        long lowerId = Math.min(first.id(), second.id());
        long higherId = Math.max(first.id(), second.id());

        String costOnly = preferences("[{\"type\":\"LOWEST_TOTAL_COST\"}]");
        String session = accounts.login(REQUESTER_USERNAME);
        JsonNode firstResponse = dataOf(post(costOnly, session));
        JsonNode secondResponse = dataOf(post(costOnly, session));

        assertThat(firstResponse.path("recommendationResults"))
                .extracting(node -> node.path("offerId").asLong())
                .containsExactly(lowerId, higherId);
        assertThat(secondResponse.path("recommendationResults"))
                .extracting(node -> node.path("offerId").asLong())
                .containsExactly(lowerId, higherId);

        JsonNode readBack = readDetail(firstResponse.path("requestId").asLong(), session);
        assertThat(readBack.path("recommendationResults"))
                .extracting(node -> node.path("offerId").asLong())
                .containsExactly(lowerId, higherId);
    }

    @Test
    void gpuModelPreferenceMatchesExactNameOnlyAndKeepsEligibility() throws Exception {
        // 精确相等口径：「RTX 4090 D」不算「RTX 4090」的优先型号，即使费用更低也排在非优先组。
        OfferRow exact = insertOffer("NVIDIA RTX 4090", "11.00", "CNY");
        OfferRow variant = insertOffer("NVIDIA RTX 4090 D", "10.00", "CNY");
        OfferRow unrelated = insertOffer("NVIDIA RTX 4080", "10.50", "CNY");

        String modelFirst = preferences("""
                [{"type":"GPU_MODEL","value":"NVIDIA RTX 4090"},{"type":"LOWEST_TOTAL_COST"}]""");
        JsonNode data = dataOf(post(modelFirst, accounts.login(REQUESTER_USERNAME)));

        assertThat(data.path("status").asText()).isEqualTo("MATCHED");
        // 优先组只有型号名精确相等的方案；变体与无关型号按费用升序殿后，候选资格全部保留。
        assertThat(data.path("recommendationResults"))
                .extracting(node -> node.path("offerId").asLong())
                .containsExactly(exact.id(), variant.id(), unrelated.id());
        assertThat(data.path("recommendationResults"))
                .extracting(node -> node.path("gpuModelName").asText())
                .containsExactly("NVIDIA RTX 4090", "NVIDIA RTX 4090 D", "NVIDIA RTX 4080");
    }

    @Test
    void resultRowsCarrySortBasisExplainingTheirPosition() throws Exception {
        insertOffer("NVIDIA RTX 4090", "11.00", "CNY");
        insertOffer("NVIDIA RTX 4080", "10.00", "CNY");

        String modelFirst = preferences("""
                [{"type":"GPU_MODEL","value":"NVIDIA RTX 4090"},{"type":"LOWEST_TOTAL_COST"}]""");
        JsonNode results = dataOf(post(modelFirst, accounts.login(REQUESTER_USERNAME)))
                .path("recommendationResults");
        assertThat(results).hasSize(2);

        for (JsonNode result : results) {
            JsonNode sortBasis = result.path("sortBasis");
            assertThat(sortBasis.isArray()).as("sortBasis=%s", sortBasis).isTrue();
            // 逐项偏好与稳定顺序都出现在排序依据里，行内标明该偏好对本行的匹配结果。
            List<String> types = new ArrayList<>();
            sortBasis.forEach(entry -> types.add(entry.path("type").asText()));
            assertThat(types).containsExactly("GPU_MODEL", "LOWEST_TOTAL_COST", "STABLE_ORDER");
        }

        JsonNode preferred = results.get(0);
        assertThat(preferred.path("sortBasis").get(0).path("matched").asBoolean()).isTrue();
        JsonNode nonPreferred = results.get(1);
        assertThat(nonPreferred.path("sortBasis").get(0).path("matched").asBoolean()).isFalse();
        assertThat(nonPreferred.path("sortBasis").get(0).path("value").asText())
                .isEqualTo("NVIDIA RTX 4090");
    }

    @Test
    void unsupportedOrMalformedPreferencesAreRejectedWithoutWriting() throws Exception {
        long requestCountBefore = requestCount();

        String[] invalidBodies = {
                // 用户确认口径：本次不支持的偏好类型整单拒绝，不静默忽略。
                preferences("[{\"type\":\"HIGHEST_BENCHMARK\"}]"),
                // 排序偏好必须是数组（沿用 01 票夹具结构），对象与标量都拒绝。
                preferences("{\"type\":\"LOWEST_TOTAL_COST\"}"),
                preferences("42"),
                // 每一项偏好必须是对象。
                preferences("[\"LOWEST_TOTAL_COST\"]"),
                // GPU_MODEL 必须携带非空白型号名。
                preferences("[{\"type\":\"GPU_MODEL\"}]"),
                preferences("[{\"type\":\"GPU_MODEL\",\"value\":\"   \"}]"),
                // LOWEST_TOTAL_COST 不携带型号名；未知字段一律拒绝，避免静默改写用户偏好。
                preferences("[{\"type\":\"LOWEST_TOTAL_COST\",\"value\":\"NVIDIA RTX 4090\"}]"),
                preferences("[{\"type\":\"LOWEST_TOTAL_COST\",\"direction\":\"ASC\"}]"),
                // type 缺失或空白同样无法解释为任何已支持偏好。
                preferences("[{\"value\":\"NVIDIA RTX 4090\"}]"),
                preferences("[{\"type\":\"   \"}]")
        };
        String session = accounts.login(REQUESTER_USERNAME);
        for (String body : invalidBodies) {
            HttpResponse<String> response = post(body, session);
            assertThat(response.statusCode()).as("body=%s -> %s", body, response.body()).isEqualTo(400);
            assertThat(objectMapper.readTree(response.body()).path("code").asText())
                    .as("body=%s", body).isEqualTo("INVALID_INPUT");
        }
        assertThat(requestCount()).as("非法偏好不写入任何选型需求").isEqualTo(requestCountBefore);
    }

    private Instant verifiedTwoHoursAgo() {
        return Instant.now().minus(Duration.ofHours(2));
    }

    private String preferences(String preferencesJson) {
        return "{\"content\":\"为训练任务挑一台 4090\",\"sortPreferences\":" + preferencesJson
                + ",\"rentalDurationHours\":" + DURATION_HOURS
                + ",\"budgetAmount\":500.00,\"currency\":\"CNY\"}";
    }

    private JsonNode dataOf(HttpResponse<String> response) throws Exception {
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).as("body=%s", response.body()).isEqualTo("0");
        return body.path("data");
    }

    private JsonNode readDetail(long requestId, String session) throws Exception {
        HttpResponse<String> readBack = get(PATH + "/" + requestId, session);
        assertThat(readBack.statusCode()).as("body=%s", readBack.body()).isEqualTo(200);
        return objectMapper.readTree(readBack.body()).path("data");
    }

    private HttpResponse<String> post(String jsonBody, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(PATH)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    private long requestCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM recommendation_request", Long.class);
    }

    private record OfferRow(long id, long quoteId, BigDecimal expectedCost) {
    }

    /** 插入一条满足 02 票全部预算内资格的方案：有效报价、完整费用、入口已确认可用。 */
    private OfferRow insertOffer(String gpuModelName, String unitPrice, String currency) {
        sequence++;
        long platformId = insertPlatform("https://sort-platform-" + sequence + ".example");
        long gpuModelId = insertGpuModel(gpuModelName, "https://sort-vendor-" + sequence + ".example");
        String sourceUrl = "https://sort-platform-" + sequence + ".example/offers/x";
        String entryUrl = "https://rent.example/sort/" + sequence;

        jdbcTemplate.update("INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, "
                        + "source_url, rental_entry_url, entry_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                platformId, gpuModelId, GPU_COUNT, CONFIG, sourceUrl, entryUrl, "CONFIRMED_AVAILABLE");
        long offerId = jdbcTemplate.queryForObject("SELECT id FROM offer WHERE source_url = ?",
                Long.class, sourceUrl);

        jdbcTemplate.update(connection -> {
            java.sql.PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO reference_quote (offer_id, source_url, currency, billing_mode, unit_price, "
                            + "fixed_fee, billing_quantity, mandatory_fee, verified_at, expires_at) "
                            + "VALUES (?, ?, ?, 'PER_GPU_HOUR', ?, 0.00, 2.0000, 0.00, ?, ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, offerId);
            statement.setString(2, sourceUrl + "/quote");
            statement.setString(3, currency);
            statement.setBigDecimal(4, new BigDecimal(unitPrice));
            Instant verifiedAt = verifiedTwoHoursAgo();
            statement.setTimestamp(5, Timestamp.from(verifiedAt));
            statement.setTimestamp(6, Timestamp.from(verifiedAt.plus(Duration.ofHours(24))));
            return statement;
        });
        long quoteId = jdbcTemplate.queryForObject(
                "SELECT id FROM reference_quote WHERE offer_id = ?", Long.class, offerId);
        BigDecimal expectedCost = new BigDecimal(unitPrice)
                .multiply(BigDecimal.valueOf(GPU_COUNT))
                .multiply(new BigDecimal(DURATION_HOURS))
                .setScale(2);
        return new OfferRow(offerId, quoteId, expectedCost);
    }

    private long insertPlatform(String sourceUrl) {
        jdbcTemplate.update("INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified) VALUES (?, ?, ?, TRUE)",
                "排序平台", sourceUrl, 24);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM platform WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }

    private long insertGpuModel(String name, String sourceUrl) {
        jdbcTemplate.update("INSERT INTO gpu_model (name, parameters, source_url) VALUES (?, ?, ?)",
                name, "24GB GDDR6X", sourceUrl);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM gpu_model WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }
}
