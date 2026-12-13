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
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 02 票验收：按必须满足的条件与预算筛选推荐结果（POST /api/v1/recommendation-requests）。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，全部请求走真实 HTTP。
 * 身份一律来自真实注册与登录；方案、报价与入口状态直接写入迁移后的表。
 * 报价的核验时间按测试运行时刻派生，避免固定日期在以后某天变成历史报价。
 *
 * <p>本票确认口径：
 * <ul>
 *   <li>预算内推荐必须同时具备有效报价、完整预计总费用、官方入口已确认可用、
 *       同币种且预计总费用不超过预算，并满足用户已确认的必须条件；</li>
 *   <li>可核实的必须条件为卡数（精确相等）与总费用上限（不超过）；显存、CPU、
 *       内存、存储只有自由文本，按 3-3 的已确认结论一律无法核实，因此含这类条件的
 *       请求保留原条件但返回无匹配方案（用户确认：201 + NO_MATCH，不把无法核实当达标）；</li>
 *   <li>缺少租用时长或预算金额与币种时无法给出预算内推荐，按待补充保存，
 *       对应追问与回答由 04 票实现；</li>
 *   <li>结果按方案编号升序稳定排列，排序偏好由 03 票实现，本票不解释偏好。</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HardConditionMatchTest {

    private static final String REQUESTER_USERNAME = "recommend-requester";

    private static final String OTHER_USERNAME = "recommend-other";

    private static final String ADMIN_USERNAME = "recommend-admin";

    private static final String PATH = "/api/v1/recommendation-requests";

    private static final String TWO_GPU_CONFIG = "2 x RTX 4090 / 32 vCPU / 128GB / 1TB NVMe";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private AccountSessionFixture accounts;

    private int offerSequence;

    @BeforeEach
    void prepareAccounts() throws Exception {
        cleanTables();
        accounts = new AccountSessionFixture(port, objectMapper);
        accounts.register(REQUESTER_USERNAME);
        accounts.register(OTHER_USERNAME);
        Long adminId = accounts.register(ADMIN_USERNAME);
        jdbcTemplate.update("UPDATE account SET is_admin = TRUE WHERE id = ?", adminId);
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
    void matchedCandidatesMeetVerifiableConditionsBudgetAndEntry() throws Exception {
        // 唯一应进入结果的方案：2 卡、有效报价 210.00 CNY、入口已确认可用。
        OfferRow matching = insertOffer(2, "10.00", "5.00", "5.00", "CNY", validQuote(),
                "CONFIRMED_AVAILABLE");
        // 其余方案各违反一项必须条件，均不得出现在预算内推荐中。
        insertOffer(2, "15.00", "5.00", "5.00", "CNY", validQuote(), "CONFIRMED_AVAILABLE");
        insertOffer(4, "1.00", "5.00", "5.00", "CNY", validQuote(), "CONFIRMED_AVAILABLE");
        insertOffer(2, "10.00", "5.00", "5.00", "CNY", validQuote(), "UNCONFIRMED");
        insertOffer(2, "10.00", "5.00", "5.00", "CNY", validQuote(), "CONFIRMED_INVALID");
        insertOffer(2, "10.00", "5.00", "5.00", "CNY", historicalQuote(), "CONFIRMED_AVAILABLE");
        insertOffer(2, "10.00", "5.00", "5.00", "USD", validQuote(), "CONFIRMED_AVAILABLE");
        // 必收项缺失：预计总费用不完整，缺费方案不进入预算内推荐。
        insertOffer(2, "10.00", "5.00", null, "CNY", validQuote(), "CONFIRMED_AVAILABLE");
        // 待核验报价：尚无成功核验结果，同样不进入预算内推荐。
        insertOffer(2, "10.00", "5.00", "5.00", "CNY", null, "CONFIRMED_AVAILABLE");

        JsonNode conditions = objectMapper.readTree("{\"gpuCount\":2,\"maxTotalCost\":250.00}");
        HttpResponse<String> response = post(submissionBody(conditions, 10, "250.00", "CNY"),
                accounts.login(REQUESTER_USERNAME));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(201);
        JsonNode data = dataOf(response);

        assertThat(data.path("requestId").asLong()).isPositive();
        assertThat(data.path("status").asText()).isEqualTo("MATCHED");
        assertThat(data.path("mustSatisfyConditions")).isEqualTo(conditions);
        assertThat(data.path("rentalDurationHours").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(data.path("budgetAmount").decimalValue()).isEqualByComparingTo("250.00");
        assertThat(data.path("currency").asText()).isEqualTo("CNY");

        JsonNode results = data.path("recommendationResults");
        assertThat(results).hasSize(1);
        JsonNode result = results.get(0);
        assertThat(result.path("offerId").asLong()).isEqualTo(matching.id());
        assertThat(result.path("gpuModelName").asText()).isEqualTo("NVIDIA RTX 4090");
        assertThat(result.path("gpuCount").asInt()).isEqualTo(2);
        assertThat(result.path("configuration").asText()).isEqualTo(TWO_GPU_CONFIG);
        assertThat(result.path("estimatedTotalCost").decimalValue()).isEqualByComparingTo("210.00");
        assertThat(result.path("currency").asText()).isEqualTo("CNY");
        assertThat(result.path("status").asText()).isEqualTo("MATCHED");
        assertThat(result.path("entryStatus").asText()).isEqualTo("CONFIRMED_AVAILABLE");
        assertThat(result.path("rentalEntryUrl").asText()).isEqualTo(matching.entryUrl());

        // 本人回查：4-1 的读取入口返回同一条需求与本次筛选结果。
        long requestId = data.path("requestId").asLong();
        HttpResponse<String> readBack = get(PATH + "/" + requestId, accounts.login(REQUESTER_USERNAME));
        assertThat(readBack.statusCode()).as("body=%s", readBack.body()).isEqualTo(200);
        JsonNode readData = objectMapper.readTree(readBack.body()).path("data");
        assertThat(readData.path("requestId").asLong()).isEqualTo(requestId);
        assertThat(readData.path("status").asText()).isEqualTo("MATCHED");
        assertThat(readData.path("mustSatisfyConditions")).isEqualTo(conditions);
        assertThat(readData.path("recommendationResults")).hasSize(1);
        assertThat(readData.path("recommendationResults").get(0).path("offerId").asLong())
                .isEqualTo(matching.id());
        assertThat(readData.path("recommendationResults").get(0).path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo("210.00");

        // 结果归属：需求记在当前账号名下，结果行保存本次使用的方案、报价与费用。
        assertThat(requestAccountId(requestId)).isEqualTo(accountId(REQUESTER_USERNAME));
        assertThat(resultCount(requestId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT quote_id FROM recommendation_result WHERE recommendation_request_id = ?",
                Long.class, requestId)).isEqualTo(matching.quoteId());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT estimated_total_cost FROM recommendation_result WHERE recommendation_request_id = ?",
                BigDecimal.class, requestId)).isEqualByComparingTo("210.00");

        // 他人与管理员都按不可见处理：4-1 的本人范围不因本票放宽。
        assertDemandNotFound(get(PATH + "/" + requestId, accounts.login(OTHER_USERNAME)));
        assertDemandNotFound(get(PATH + "/" + requestId, accounts.login(ADMIN_USERNAME)));
    }

    @Test
    void unverifiableMustConditionsYieldNoMatchKeepingOriginalConditions() throws Exception {
        insertOffer(2, "10.00", "5.00", "5.00", "CNY", validQuote(), "CONFIRMED_AVAILABLE");

        // 显存只在 gpu_model.parameters 自由文本里：按 3-3 的已确认结论不得当作达标证据。
        JsonNode vram = objectMapper.readTree("{\"gpuCount\":2,\"minGpuMemoryGb\":24}");
        HttpResponse<String> vramResponse = post(submissionBody(vram, 10, "250.00", "CNY"),
                accounts.login(REQUESTER_USERNAME));
        assertThat(vramResponse.statusCode()).as("body=%s", vramResponse.body()).isEqualTo(201);
        JsonNode vramData = dataOf(vramResponse);
        assertThat(vramData.path("status").asText()).isEqualTo("NO_MATCH");
        assertThat(vramData.path("recommendationResults")).isEmpty();
        // 原条件原样保存，不做自动放宽。
        assertThat(vramData.path("mustSatisfyConditions")).isEqualTo(vram);
        assertThat(resultCount(vramData.path("requestId").asLong())).isZero();
        assertThat(requestStatus(vramData.path("requestId").asLong())).isEqualTo("NO_MATCH");

        // 配套配置为自由文本的 CPU、内存、存储最低要求同样无法核实（3-3 已确认口径）。
        JsonNode configuration = objectMapper.readTree("{\"minCpu\":\"64 vCPU\",\"minMemory\":\"512GB\"}");
        HttpResponse<String> configResponse = post(submissionBody(configuration, 10, "250.00", "CNY"),
                accounts.login(REQUESTER_USERNAME));
        assertThat(configResponse.statusCode()).as("body=%s", configResponse.body()).isEqualTo(201);
        JsonNode configData = dataOf(configResponse);
        assertThat(configData.path("status").asText()).isEqualTo("NO_MATCH");
        assertThat(configData.path("recommendationResults")).isEmpty();
        assertThat(configData.path("mustSatisfyConditions")).isEqualTo(configuration);
        assertThat(resultCount(configData.path("requestId").asLong())).isZero();

        // 显存要求允许用户按自由文本写法提交（如「24GB」）：不因写法拒绝整单，仍按无法核实处理。
        JsonNode vramText = objectMapper.readTree("{\"minGpuMemoryGb\":\"24GB\"}");
        HttpResponse<String> textResponse = post(submissionBody(vramText, 10, "250.00", "CNY"),
                accounts.login(REQUESTER_USERNAME));
        assertThat(textResponse.statusCode()).as("body=%s", textResponse.body()).isEqualTo(201);
        assertThat(dataOf(textResponse).path("status").asText()).isEqualTo("NO_MATCH");
        assertThat(dataOf(textResponse).path("mustSatisfyConditions")).isEqualTo(vramText);
    }

    @Test
    void maxTotalCostConditionAppliesWithinRequestCurrency() throws Exception {
        // 预算 1000.00 充足，但总费用上限 200.00：预计总费用 210.00 仍超出上限，不进入结果。
        insertOffer(2, "10.00", "5.00", "5.00", "CNY", validQuote(), "CONFIRMED_AVAILABLE");

        JsonNode tooLow = objectMapper.readTree("{\"gpuCount\":2,\"maxTotalCost\":200.00}");
        HttpResponse<String> rejected = post(submissionBody(tooLow, 10, "1000.00", "CNY"),
                accounts.login(REQUESTER_USERNAME));
        assertThat(rejected.statusCode()).as("body=%s", rejected.body()).isEqualTo(201);
        assertThat(dataOf(rejected).path("status").asText()).isEqualTo("NO_MATCH");
        assertThat(dataOf(rejected).path("recommendationResults")).isEmpty();

        // 上限提高到恰好等于预计总费用：边界含等于，进入结果。
        JsonNode equal = objectMapper.readTree("{\"gpuCount\":2,\"maxTotalCost\":210.00}");
        HttpResponse<String> accepted = post(submissionBody(equal, 10, "1000.00", "CNY"),
                accounts.login(REQUESTER_USERNAME));
        assertThat(accepted.statusCode()).as("body=%s", accepted.body()).isEqualTo(201);
        assertThat(dataOf(accepted).path("status").asText()).isEqualTo("MATCHED");
        assertThat(dataOf(accepted).path("recommendationResults")).hasSize(1);
    }

    @Test
    void missingInputIsReportedBeforeUnverifiableCondition() throws Exception {
        // 缺租用时长且含无法核实的显存要求：输入完整性优先，按待补充保存（规格第 2 节）。
        // 补答时长后由 04 票重新判断，此时无法核实条件仍不产生达标候选。
        insertOffer(2, "10.00", "5.00", "5.00", "CNY", validQuote(), "CONFIRMED_AVAILABLE");
        JsonNode conditions = objectMapper.readTree("{\"gpuCount\":2,\"minGpuMemoryGb\":24}");
        HttpResponse<String> response = post("""
                {"content":"为训练任务选两台 4090","mustSatisfyConditions":{"gpuCount":2,"minGpuMemoryGb":24},
                 "budgetAmount":250.00,"currency":"CNY"}""", accounts.login(REQUESTER_USERNAME));

        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(201);
        JsonNode data = dataOf(response);
        assertThat(data.path("status").asText()).isEqualTo("PENDING_INPUT");
        assertThat(data.path("recommendationResults")).isEmpty();
        assertThat(data.path("mustSatisfyConditions")).isEqualTo(conditions);
        assertThat(resultCount(data.path("requestId").asLong())).isZero();
    }

    @Test
    void savedResultKeepsSnapshotWhenEntryLaterBecomesInvalid() throws Exception {
        OfferRow offer = insertOffer(2, "10.00", "5.00", "5.00", "CNY", validQuote(),
                "CONFIRMED_AVAILABLE");
        JsonNode data = dataOf(post(submissionBody(null, 10, "250.00", "CNY"),
                accounts.login(REQUESTER_USERNAME)));
        long requestId = data.path("requestId").asLong();
        assertThat(data.path("recommendationResults").get(0).path("rentalEntryUrl").asText())
                .isEqualTo(offer.entryUrl());

        // 入口在筛选后被确认失效：回查仍返回当次保存的结果，但不给出可跳转地址。
        jdbcTemplate.update("UPDATE offer SET entry_status = 'CONFIRMED_INVALID' WHERE id = ?", offer.id());
        JsonNode readBack = objectMapper.readTree(get(PATH + "/" + requestId,
                accounts.login(REQUESTER_USERNAME)).body()).path("data");
        assertThat(readBack.path("status").asText()).isEqualTo("MATCHED");
        assertThat(readBack.path("recommendationResults")).hasSize(1);
        assertThat(readBack.path("recommendationResults").get(0).path("entryStatus").asText())
                .isEqualTo("CONFIRMED_INVALID");
        assertThat(readBack.path("recommendationResults").get(0).path("rentalEntryUrl").isMissingNode()).isTrue();
    }

    @Test
    void missingDurationOrBudgetLeavesRequestPendingInput() throws Exception {
        insertOffer(2, "10.00", "5.00", "5.00", "CNY", validQuote(), "CONFIRMED_AVAILABLE");

        // 缺预算币种与金额：无法判断预算是否满足，按待补充保存。
        HttpResponse<String> noBudget = post("""
                {"content":"为训练任务选两台 4090","mustSatisfyConditions":{"gpuCount":2},
                 "rentalDurationHours":10}""", accounts.login(REQUESTER_USERNAME));
        assertThat(noBudget.statusCode()).as("body=%s", noBudget.body()).isEqualTo(201);
        assertThat(dataOf(noBudget).path("status").asText()).isEqualTo("PENDING_INPUT");
        assertThat(dataOf(noBudget).path("recommendationResults")).isEmpty();
        assertThat(resultCount(dataOf(noBudget).path("requestId").asLong())).isZero();

        // 缺租用时长：无法计算预计总费用，按待补充保存。
        HttpResponse<String> noDuration = post("""
                {"content":"为训练任务选两台 4090","mustSatisfyConditions":{"gpuCount":2},
                 "budgetAmount":250.00,"currency":"CNY"}""", accounts.login(REQUESTER_USERNAME));
        assertThat(noDuration.statusCode()).as("body=%s", noDuration.body()).isEqualTo(201);
        assertThat(dataOf(noDuration).path("status").asText()).isEqualTo("PENDING_INPUT");
        assertThat(dataOf(noDuration).path("recommendationResults")).isEmpty();

        // 两者都缺时同样是待补充，不产生任何结果。
        HttpResponse<String> missingBoth = post("""
                {"content":"为训练任务选两台 4090"}""", accounts.login(REQUESTER_USERNAME));
        assertThat(missingBoth.statusCode()).as("body=%s", missingBoth.body()).isEqualTo(201);
        assertThat(dataOf(missingBoth).path("status").asText()).isEqualTo("PENDING_INPUT");
        assertThat(dataOf(missingBoth).path("recommendationResults")).isEmpty();
    }

    @Test
    void invalidOrAnonymousSubmissionIsRejectedWithoutWriting() throws Exception {
        long requestCountBefore = requestCount();

        // 未登录：先按 401 拒绝，不读取、不写入任何选型需求。
        HttpResponse<String> anonymous = post("""
                {"content":"为训练任务选两台 4090","rentalDurationHours":10,
                 "budgetAmount":250.00,"currency":"CNY"}""", null);
        assertThat(anonymous.statusCode()).isEqualTo(401);
        assertThat(objectMapper.readTree(anonymous.body()).path("code").asText()).isEqualTo("AUTH_REQUIRED");
        assertThat(requestCount()).isEqualTo(requestCountBefore);

        String[] invalidBodies = {
                // 需求内容缺失或空白。
                """
                {"content":"   ","rentalDurationHours":10,"budgetAmount":250.00,"currency":"CNY"}""",
                // 预算金额与币种必须成对出现。
                """
                {"content":"选型","rentalDurationHours":10,"budgetAmount":250.00}""",
                """
                {"content":"选型","rentalDurationHours":10,"currency":"CNY"}""",
                // 预算金额必须大于 0，币种不能空白。
                """
                {"content":"选型","rentalDurationHours":10,"budgetAmount":0,"currency":"CNY"}""",
                """
                {"content":"选型","rentalDurationHours":10,"budgetAmount":250.00,"currency":" "}""",
                // 租用时长必须大于 0。
                """
                {"content":"选型","rentalDurationHours":0,"budgetAmount":250.00,"currency":"CNY"}""",
                // 卡数必须为正整数。
                """
                {"content":"选型","mustSatisfyConditions":{"gpuCount":0},"rentalDurationHours":10,
                 "budgetAmount":250.00,"currency":"CNY"}""",
                """
                {"content":"选型","mustSatisfyConditions":{"gpuCount":2.5},"rentalDurationHours":10,
                 "budgetAmount":250.00,"currency":"CNY"}""",
                // 总费用上限必须大于 0。
                """
                {"content":"选型","mustSatisfyConditions":{"maxTotalCost":-1},"rentalDurationHours":10,
                 "budgetAmount":250.00,"currency":"CNY"}""",
                // 必须条件必须是对象，而不是数组或标量。
                """
                {"content":"选型","mustSatisfyConditions":[{"gpuCount":2}],"rentalDurationHours":10,
                 "budgetAmount":250.00,"currency":"CNY"}""",
                // 请求体不是合法 JSON。
                """
                {"content":"选型","""
        };
        String session = accounts.login(REQUESTER_USERNAME);
        for (String body : invalidBodies) {
            HttpResponse<String> response = post(body, session);
            assertThat(response.statusCode()).as("body=%s -> %s", body, response.body()).isEqualTo(400);
            assertThat(objectMapper.readTree(response.body()).path("code").asText())
                    .as("body=%s", body).isEqualTo("INVALID_INPUT");
        }
        assertThat(requestCount()).as("非法请求不写入任何选型需求").isEqualTo(requestCountBefore);
    }

    @Test
    void candidatesKeepStableOfferIdOrderWithoutPreferences() throws Exception {
        OfferRow first = insertOffer(2, "5.00", "0.00", "0.00", "CNY", validQuote(), "CONFIRMED_AVAILABLE");
        OfferRow second = insertOffer(2, "6.00", "0.00", "0.00", "CNY", validQuote(), "CONFIRMED_AVAILABLE");

        String session = accounts.login(REQUESTER_USERNAME);
        JsonNode firstResponse = dataOf(post(submissionBody(null, 10, "250.00", "CNY"), session));
        JsonNode secondResponse = dataOf(post(submissionBody(null, 10, "250.00", "CNY"), session));

        // 无排序偏好时按方案编号升序，重复请求顺序一致（排序偏好由 03 票实现）。
        long firstId = Math.min(first.id(), second.id());
        long secondId = Math.max(first.id(), second.id());
        assertThat(firstResponse.path("recommendationResults"))
                .extracting(node -> node.path("offerId").asLong())
                .containsExactly(firstId, secondId);
        assertThat(secondResponse.path("recommendationResults"))
                .extracting(node -> node.path("offerId").asLong())
                .containsExactly(firstId, secondId);
    }

    private Instant validQuote() {
        return Instant.now().minus(Duration.ofHours(2));
    }

    /** 历史报价：核验 48 小时前，到期 24 小时前，已超过报价有效期。 */
    private Instant historicalQuote() {
        return Instant.now().minus(Duration.ofHours(48));
    }

    private String submissionBody(JsonNode conditions, Number durationHours, String budget, String currency)
            throws Exception {
        StringBuilder body = new StringBuilder("{\"content\":\"为训练任务选两台 4090\"");
        if (conditions != null) {
            body.append(",\"mustSatisfyConditions\":").append(objectMapper.writeValueAsString(conditions));
        }
        if (durationHours != null) {
            body.append(",\"rentalDurationHours\":").append(durationHours);
        }
        if (budget != null) {
            body.append(",\"budgetAmount\":").append(budget);
        }
        if (currency != null) {
            body.append(",\"currency\":\"").append(currency).append('"');
        }
        return body.append('}').toString();
    }

    private JsonNode dataOf(HttpResponse<String> response) throws Exception {
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).as("body=%s", response.body()).isEqualTo("0");
        return body.path("data");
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

    private void assertDemandNotFound(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(404);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("DEMAND_NOT_FOUND");
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    private long requestCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM recommendation_request", Long.class);
    }

    private long requestAccountId(long requestId) {
        return jdbcTemplate.queryForObject("SELECT account_id FROM recommendation_request WHERE id = ?",
                Long.class, requestId);
    }

    private String requestStatus(long requestId) {
        return jdbcTemplate.queryForObject("SELECT status FROM recommendation_request WHERE id = ?",
                String.class, requestId);
    }

    private long resultCount(long requestId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM recommendation_result WHERE recommendation_request_id = ?",
                Long.class, requestId);
    }

    /** 建方案时写入库内的编号、报价编号与官方租赁入口地址，供验收断言使用。 */
    private record OfferRow(long id, long quoteId, String entryUrl) {
    }

    private OfferRow insertOffer(int gpuCount, String unitPrice, String fixedFee, String mandatoryFee,
                                 String currency, Instant verifiedAt, String entryStatus) {
        offerSequence++;
        long platformId = insertPlatform("https://recommend-platform-" + offerSequence + ".example");
        long gpuModelId = insertGpuModel("https://recommend-vendor-" + offerSequence + ".example");
        String sourceUrl = "https://recommend-platform-" + offerSequence + ".example/offers/x";
        String entryUrl = "https://rent.example/recommend/" + offerSequence;

        jdbcTemplate.update("INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, "
                        + "source_url, rental_entry_url, entry_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                platformId, gpuModelId, gpuCount, TWO_GPU_CONFIG, sourceUrl, entryUrl, entryStatus);
        long offerId = jdbcTemplate.queryForObject("SELECT id FROM offer WHERE source_url = ?",
                Long.class, sourceUrl);

        // 未提供核验时间表示该方案尚无报价（待核验报价），不能进入预算内推荐。
        if (verifiedAt == null) {
            return new OfferRow(offerId, 0L, entryUrl);
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        Instant verification = verifiedAt;
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO reference_quote (offer_id, source_url, currency, billing_mode, unit_price, "
                            + "fixed_fee, billing_quantity, mandatory_fee, verified_at, expires_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, offerId);
            statement.setString(2, sourceUrl + "/quote");
            statement.setString(3, currency);
            statement.setString(4, "PER_GPU_HOUR");
            statement.setBigDecimal(5, new BigDecimal(unitPrice));
            statement.setBigDecimal(6, fixedFee == null ? null : new BigDecimal(fixedFee));
            statement.setBigDecimal(7, new BigDecimal("2.0000"));
            statement.setBigDecimal(8, mandatoryFee == null ? null : new BigDecimal(mandatoryFee));
            statement.setTimestamp(9, Timestamp.from(verification));
            statement.setTimestamp(10, Timestamp.from(verification.plus(Duration.ofHours(24))));
            return statement;
        }, keyHolder);
        long quoteId = keyHolder.getKey().longValue();
        return new OfferRow(offerId, quoteId, entryUrl);
    }

    private long insertPlatform(String sourceUrl) {
        jdbcTemplate.update("INSERT INTO platform (name, source_url, quote_validity_hours) VALUES (?, ?, ?)",
                "推荐平台", sourceUrl, 24);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM platform WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }

    private long insertGpuModel(String sourceUrl) {
        jdbcTemplate.update("INSERT INTO gpu_model (name, parameters, source_url) VALUES (?, ?, ?)",
                "NVIDIA RTX 4090", "24GB GDDR6X", sourceUrl);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM gpu_model WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }
}
