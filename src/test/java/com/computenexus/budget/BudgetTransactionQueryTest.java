package com.computenexus.budget;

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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 06 票验收：负责人回查团队及项目预算流水。
 *
 * <p>真实内嵌容器 + 真实 H2 + Flyway 迁移。流水全部由 05 票的真实批准入口生成：
 * 成员经真实提交与负责人经真实批准产生一对同操作编号的团队与项目流水，
 * 再用 {@code GET /api/v1/teams/{teamId}/budget-transactions} 回查，核对两级记录、
 * 过滤与分页。身份只来自真实登录，不伪造会话。
 *
 * <p>只实现读取：本票不新增任何写入入口，基准数据按迁移后的最小表结构直接写入。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BudgetTransactionQueryTest {

    private static final String PASSWORD = "BudgetLedger!2026";

    private static final String OWNER_A_USERNAME = "ledger-owner-a";

    private static final String MEMBER_A1_USERNAME = "ledger-member-a1";

    private static final String OWNER_B_USERNAME = "ledger-owner-b";

    private static final String MEMBER_B1_USERNAME = "ledger-member-b1";

    private static final String UNJOINED_USERNAME = "ledger-unjoined";

    private static final String REQUESTED_AMOUNT = "1894.00";

    private static final String RENTAL_DURATION_HOURS = "24";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private Long ownerAId;

    private Long memberA1Id;

    private Long teamAId;

    private Long teamBId;

    private Long projectA1Id;

    private Long projectA2Id;

    private Long projectB1Id;

    private Long offerId;

    private int offerSequence;

    @BeforeEach
    void prepareAccountsTeamsAndOffer() throws Exception {
        cleanTables();

        ownerAId = register(OWNER_A_USERNAME);
        memberA1Id = register(MEMBER_A1_USERNAME);
        Long ownerBId = register(OWNER_B_USERNAME);
        Long memberB1Id = register(MEMBER_B1_USERNAME);
        register(UNJOINED_USERNAME);

        teamAId = newTeam("流水团队A", ownerAId);
        teamBId = newTeam("流水团队B", ownerBId);
        projectA1Id = newProject("流水项目A1", teamAId);
        projectA2Id = newProject("流水项目A2", teamAId);
        projectB1Id = newProject("流水项目B1", teamBId);

        insertMembership(teamAId, memberA1Id);
        insertMembership(teamBId, memberB1Id);

        insertBudget(teamAId, "10000.00");
        insertBudget(teamBId, "10000.00");
        insertProjectBudget(teamAId, projectA1Id, "5000.00");
        insertProjectBudget(teamAId, projectA2Id, "5000.00");
        insertProjectBudget(teamBId, projectB1Id, "5000.00");

        offerId = insertOfferWithQuote(new BigDecimal("9.50"), new BigDecimal("50.00"),
                new BigDecimal("20.00"), "CNY");
    }

    @AfterEach
    void cleanTables() {
        // 预算流水先删：它同时引用团队、项目与算力申请，必须早于被引用表。
        jdbcTemplate.update("DELETE FROM budget_transaction");
        jdbcTemplate.update("DELETE FROM approval_record");
        jdbcTemplate.update("DELETE FROM application_snapshot");
        jdbcTemplate.update("DELETE FROM compute_application");
        jdbcTemplate.update("DELETE FROM project_budget");
        jdbcTemplate.update("DELETE FROM team_budget");
        jdbcTemplate.update("DELETE FROM team_membership");
        jdbcTemplate.update("DELETE FROM project");
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
        jdbcTemplate.update("DELETE FROM reference_quote");
        jdbcTemplate.update("DELETE FROM offer");
        jdbcTemplate.update("DELETE FROM gpu_model");
        jdbcTemplate.update("DELETE FROM platform");
    }

    @Test
    void ownerReadsPairedTransactionsOfOneApprovedApplication() throws Exception {
        long applicationId = submitPendingApplication(teamAId, projectA1Id, MEMBER_A1_USERNAME);
        String operationNumber = approve(applicationId, OWNER_A_USERNAME);

        // 负责人按算力申请回查：同一操作编号下的团队与项目两条流水一并返回。
        HttpResponse<String> response = get(ledgerPath(teamAId)
                        + "?computeApplicationId=" + applicationId,
                login(OWNER_A_USERNAME));
        assertThat(response.statusCode()).as("负责人按申请回查预算流水应返回 200").isEqualTo(200);
        JsonNode data = dataOf(response);
        assertThat(data.path("totalItems").asLong()).isEqualTo(2);
        assertThat(data.path("page").asInt()).isEqualTo(1);
        assertThat(data.path("pageSize").asInt()).isEqualTo(20);

        JsonNode items = data.path("items");
        assertThat(items).hasSize(2);

        // 每条都保留预算对象、变动前后值与操作编号，且两级记录共用同一操作编号。
        for (JsonNode item : items) {
            assertThat(item.path("operationNumber").asText()).isEqualTo(operationNumber);
            assertThat(item.path("teamId").asLong()).isEqualTo(teamAId);
            assertThat(item.path("projectId").asLong()).isEqualTo(projectA1Id);
            assertThat(item.path("computeApplicationId").asLong()).isEqualTo(applicationId);
            assertThat(item.path("changeType").asText()).isEqualTo("OCCUPY");
            assertThat(item.path("amountBefore").decimalValue()).isEqualByComparingTo("0.00");
            assertThat(item.path("amountAfter").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
            assertThat(item.path("recordedAt").asText()).isNotBlank();
            assertThat(item.path("transactionId").asLong()).isPositive();
        }

        // 预算对象的两行分别为团队与项目。
        assertThat(items).extracting(item -> item.path("budgetObject").asText())
                .containsExactlyInAnyOrder("TEAM", "PROJECT");
    }

    @Test
    void memberAndOtherTeamOwnerCannotReadLedger() throws Exception {
        long applicationId = submitPendingApplication(teamAId, projectA1Id, MEMBER_A1_USERNAME);
        approve(applicationId, OWNER_A_USERNAME);

        // 未登录：401 AUTH_REQUIRED，不读取任何流水。
        assertError(get(ledgerPath(teamAId), null), 401, "AUTH_REQUIRED");

        // 普通成员不是负责人：403 FORBIDDEN，不返回任何流水。
        HttpResponse<String> memberRead = get(ledgerPath(teamAId), login(MEMBER_A1_USERNAME));
        assertError(memberRead, 403, "FORBIDDEN");
        assertThat(memberRead.body()).doesNotContain("operationNumber");

        // 其他团队负责人与无团队身份：按不可见处理 404 TEAM_NOT_FOUND。
        HttpResponse<String> otherOwnerRead = get(ledgerPath(teamAId), login(OWNER_B_USERNAME));
        assertError(otherOwnerRead, 404, "TEAM_NOT_FOUND");
        assertThat(otherOwnerRead.body()).doesNotContain("operationNumber");
        assertError(get(ledgerPath(teamAId), login(UNJOINED_USERNAME)), 404, "TEAM_NOT_FOUND");

        // 团队编号不存在：与「无查看范围」同一结果 404 TEAM_NOT_FOUND。
        assertError(get(ledgerPath(999999L), login(OWNER_A_USERNAME)), 404, "TEAM_NOT_FOUND");

        // 被拒后负责人仍能读到本团队流水，拒绝不改变数据。
        HttpResponse<String> ownerRead = get(ledgerPath(teamAId), login(OWNER_A_USERNAME));
        assertThat(ownerRead.statusCode()).isEqualTo(200);
        assertThat(dataOf(ownerRead).path("totalItems").asLong()).isEqualTo(2);
    }

    @Test
    void ledgerIsScopedToOwnTeamEvenWhenAnotherTeamHasItsOwnTransactions() throws Exception {
        approve(submitPendingApplication(teamAId, projectA1Id, MEMBER_A1_USERNAME), OWNER_A_USERNAME);
        String otherTeamOperation = approve(
                submitPendingApplication(teamBId, projectB1Id, MEMBER_B1_USERNAME), OWNER_B_USERNAME);

        // 两个团队各有两条流水；负责人只看到本团队的两条，另一团队的操作编号不出现。
        JsonNode own = dataOf(get(ledgerPath(teamAId), login(OWNER_A_USERNAME)));
        assertThat(own.path("totalItems").asLong()).isEqualTo(2);
        assertThat(own.path("items")).allSatisfy(item -> {
            assertThat(item.path("teamId").asLong()).isEqualTo(teamAId);
            assertThat(item.path("operationNumber").asText()).isNotEqualTo(otherTeamOperation);
        });

        // 用本团队路径按另一团队的项目、申请筛选：只得到空页，不报错也不泄露记录。
        JsonNode crossProject = dataOf(get(ledgerPath(teamAId) + "?projectId=" + projectB1Id,
                login(OWNER_A_USERNAME)));
        assertThat(crossProject.path("totalItems").asLong()).isZero();
        assertThat(crossProject.path("items")).isEmpty();
    }

    @Test
    void projectFilterReturnsOnlyThatProjectsTransactions() throws Exception {
        long firstApplication = submitPendingApplication(teamAId, projectA1Id, MEMBER_A1_USERNAME);
        long secondApplication = submitPendingApplication(teamAId, projectA2Id, MEMBER_A1_USERNAME);
        long thirdApplication = submitPendingApplication(teamAId, projectA2Id, MEMBER_A1_USERNAME);
        approve(firstApplication, OWNER_A_USERNAME);
        approve(secondApplication, OWNER_A_USERNAME);
        approve(thirdApplication, OWNER_A_USERNAME);

        // 不筛选：三次批准共六条流水。
        assertThat(dataOf(get(ledgerPath(teamAId), login(OWNER_A_USERNAME))).path("totalItems").asLong())
                .isEqualTo(6);

        // 按项目筛选：只返回该项目的两条，且都属于申请该项目的那次批准。
        JsonNode projectA1 = dataOf(get(ledgerPath(teamAId) + "?projectId=" + projectA1Id,
                login(OWNER_A_USERNAME)));
        assertThat(projectA1.path("totalItems").asLong()).isEqualTo(2);
        assertThat(projectA1.path("items")).allSatisfy(item -> {
            assertThat(item.path("projectId").asLong()).isEqualTo(projectA1Id);
            assertThat(item.path("computeApplicationId").asLong()).isEqualTo(firstApplication);
        });

        JsonNode projectA2 = dataOf(get(ledgerPath(teamAId) + "?projectId=" + projectA2Id,
                login(OWNER_A_USERNAME)));
        assertThat(projectA2.path("totalItems").asLong()).isEqualTo(4);
        assertThat(projectA2.path("items")).allSatisfy(item ->
                assertThat(item.path("projectId").asLong()).isEqualTo(projectA2Id));

        // 按申请与项目组合筛选仍只得到该申请的两条：两级记录同源。
        JsonNode bothFilters = dataOf(get(ledgerPath(teamAId) + "?projectId=" + projectA2Id
                + "&computeApplicationId=" + thirdApplication, login(OWNER_A_USERNAME)));
        assertThat(bothFilters.path("totalItems").asLong()).isEqualTo(2);

        // 不存在的项目编号按可选筛选处理：空页而不是错误。
        JsonNode unknownProject = dataOf(get(ledgerPath(teamAId) + "?projectId=999999",
                login(OWNER_A_USERNAME)));
        assertThat(unknownProject.path("totalItems").asLong()).isZero();
        assertThat(unknownProject.path("items")).isEmpty();
    }

    @Test
    void paginationCoversEveryTransactionExactlyOnce() throws Exception {
        // 三个项目维度分开：项目 A1 两次批准（占用 3788.00 未超 5000.00 上限），项目 A2 一次。
        long firstApplication = submitPendingApplication(teamAId, projectA2Id, MEMBER_A1_USERNAME);
        long secondApplication = submitPendingApplication(teamAId, projectA1Id, MEMBER_A1_USERNAME);
        long thirdApplication = submitPendingApplication(teamAId, projectA1Id, MEMBER_A1_USERNAME);
        approve(firstApplication, OWNER_A_USERNAME);
        approve(secondApplication, OWNER_A_USERNAME);
        approve(thirdApplication, OWNER_A_USERNAME);

        // 三次批准六条流水，单页两条：共三页，页码从 1 开始。
        JsonNode firstPage = dataOf(get(ledgerPath(teamAId) + "?page=1&pageSize=2", login(OWNER_A_USERNAME)));
        assertThat(firstPage.path("totalItems").asLong()).isEqualTo(6);
        assertThat(firstPage.path("totalPages").asInt()).isEqualTo(3);
        assertThat(firstPage.path("page").asInt()).isEqualTo(1);
        assertThat(firstPage.path("pageSize").asInt()).isEqualTo(2);
        assertThat(firstPage.path("items")).hasSize(2);

        List<Long> transactionIds = new ArrayList<>();
        firstPage.path("items").forEach(item -> transactionIds.add(item.path("transactionId").asLong()));
        for (int page = 2; page <= 3; page++) {
            JsonNode body = dataOf(get(ledgerPath(teamAId) + "?page=" + page + "&pageSize=2",
                    login(OWNER_A_USERNAME)));
            assertThat(body.path("items")).as("第 %d 页应有两条", page).hasSize(2);
            body.path("items").forEach(item -> transactionIds.add(item.path("transactionId").asLong()));
        }

        // 三页合起来恰好覆盖六条流水，无重复、无遗漏。
        assertThat(transactionIds).hasSize(6).doesNotHaveDuplicates();
        Long storedTransactions = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM budget_transaction WHERE team_id = ?", Long.class, teamAId);
        assertThat(transactionIds).hasSize(storedTransactions.intValue());

        // 越过最后一页返回空页，仍保持总条数与总页数。
        JsonNode beyondLastPage = dataOf(get(ledgerPath(teamAId) + "?page=4&pageSize=2",
                login(OWNER_A_USERNAME)));
        assertThat(beyondLastPage.path("items")).isEmpty();
        assertThat(beyondLastPage.path("totalItems").asLong()).isEqualTo(6);
        assertThat(beyondLastPage.path("totalPages").asInt()).isEqualTo(3);
    }

    @Test
    void invalidParametersAreRejectedWithoutReadingTransactions() throws Exception {
        approve(submitPendingApplication(teamAId, projectA1Id, MEMBER_A1_USERNAME), OWNER_A_USERNAME);
        String session = login(OWNER_A_USERNAME);

        // 分页与筛选取值非法：400 INVALID_INPUT，错误响应不含流水字段。
        for (String query : List.of("?page=0", "?page=-1", "?page=abc", "?pageSize=0",
                "?pageSize=101", "?pageSize=abc", "?projectId=abc", "?projectId=0",
                "?computeApplicationId=-1", "?computeApplicationId=abc")) {
            HttpResponse<String> response = get(ledgerPath(teamAId) + query, session);
            assertError(response, 400, "INVALID_INPUT");
            assertThat(response.body()).as("失败响应不应带流水：%s", query).doesNotContain("operationNumber");
        }

        // 路径上的团队编号非正整数：同样按入参非法处理。
        assertError(get("/api/v1/teams/abc/budget-transactions", session), 400, "INVALID_INPUT");
        assertError(get("/api/v1/teams/0/budget-transactions", session), 400, "INVALID_INPUT");

        // 全部拒绝后流水仍为两条，读取路径没有改写数据。
        Long storedTransactions = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM budget_transaction WHERE team_id = ?", Long.class, teamAId);
        assertThat(storedTransactions).isEqualTo(2L);
    }

    // ---- 夹具 ----

    private void assertError(HttpResponse<String> response, int expectedStatus, String expectedCode)
            throws Exception {
        assertThat(response.statusCode()).isEqualTo(expectedStatus);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(expectedCode);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    /** 用 02 票的真实提交入口准备一笔待审批申请，返回申请编号。 */
    private long submitPendingApplication(long teamId, long projectId, String applicantUsername) throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("projectId", String.valueOf(projectId));
        body.put("offerId", String.valueOf(offerId));
        body.put("requestedAmount", REQUESTED_AMOUNT);
        body.put("rentalDurationHours", RENTAL_DURATION_HOURS);
        HttpResponse<String> response = post("/api/v1/teams/" + teamId + "/applications",
                objectMapper.writeValueAsString(body), login(applicantUsername));
        assertThat(response.statusCode()).as("提交夹具应成功返回 201").isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
    }

    /** 用 05 票的真实批准入口生成一对预算流水，返回本次操作编号。 */
    private String approve(long applicationId, String ownerUsername) throws Exception {
        HttpResponse<String> response = post("/api/v1/applications/" + applicationId + "/decisions",
                objectMapper.writeValueAsString(Map.of("action", "APPROVE")), login(ownerUsername));
        assertThat(response.statusCode()).as("批准夹具应成功返回 200").isEqualTo(200);
        String operationNumber = dataOf(response).path("approvalRecord").path("operationNumber").asText();
        assertThat(operationNumber).isNotBlank();
        return operationNumber;
    }

    private long register(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/register")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("注册账号 %s 应成功", username).isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("id").asLong();
    }

    private long newTeam(String name, Long ownerAccountId) {
        jdbcTemplate.update("INSERT INTO team (name, owner_account_id) VALUES (?, ?)", name, ownerAccountId);
        return jdbcTemplate.queryForObject("SELECT id FROM team WHERE name = ?", Long.class, name);
    }

    private long newProject(String name, Long teamId) {
        jdbcTemplate.update("INSERT INTO project (name, team_id) VALUES (?, ?)", name, teamId);
        return jdbcTemplate.queryForObject("SELECT id FROM project WHERE name = ?", Long.class, name);
    }

    private void insertMembership(Long teamId, Long accountId) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, 'ACTIVE')",
                teamId, accountId);
    }

    private void insertBudget(Long teamId, String totalBudget) {
        jdbcTemplate.update("INSERT INTO team_budget (team_id, currency, total_budget) VALUES (?, 'CNY', ?)",
                teamId, new BigDecimal(totalBudget));
    }

    private void insertProjectBudget(Long teamId, Long projectId, String projectLimit) {
        jdbcTemplate.update("""
                INSERT INTO project_budget (team_id, project_id, project_limit)
                VALUES (?, ?, ?)
                """, teamId, projectId, new BigDecimal(projectLimit));
    }

    /** 写入一条按卡计费的完整报价（有固定费用与必收项），返回方案编号。 */
    private long insertOfferWithQuote(BigDecimal unitPrice, BigDecimal fixedFee, BigDecimal mandatoryFee,
                                      String currency) {
        int seq = ++offerSequence;
        String platformSource = "https://ledger-platform.example/seq-" + seq;
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('流水平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/ledger-a100-" + seq;
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://ledger-platform.example/a100-8-" + seq;
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, 'https://ledger-platform.example/a100-8/order',
                        'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId, offerSource);
        long offer = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class, offerSource);
        LocalDateTime verifiedAt = LocalDateTime.now().minusHours(1);
        LocalDateTime expiresAt = LocalDateTime.now().plusDays(7);
        jdbcTemplate.update("""
                INSERT INTO reference_quote
                    (offer_id, source_url, currency, billing_mode, unit_price, fixed_fee,
                     billing_quantity, mandatory_fee, verified_at, expires_at)
                VALUES (?, ?, ?, 'PER_GPU_HOUR',
                        ?, ?, 8.0000, ?, ?, ?)
                """, offer, offerSource + "/quote", currency, unitPrice, fixedFee, mandatoryFee,
                Timestamp.valueOf(verifiedAt), Timestamp.valueOf(expiresAt));
        return offer;
    }

    private String ledgerPath(long teamId) {
        return "/api/v1/teams/" + teamId + "/budget-transactions";
    }

    private JsonNode dataOf(HttpResponse<String> response) throws Exception {
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        return body.path("data");
    }

    private HttpResponse<String> post(String path, String jsonBody, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path)))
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

    private String login(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/login")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("账号 %s 应能实际登录", username).isEqualTo(200);
        String sessionId = extractSessionId(response);
        assertThat(sessionId).as("登录应返回会话").isNotBlank();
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
