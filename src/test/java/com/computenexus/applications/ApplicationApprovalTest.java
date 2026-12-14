package com.computenexus.applications;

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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 05 票验收：批准待审批申请并同时占用两级预算。
 *
 * <p>真实内嵌容器 + 真实 H2 + Flyway 迁移。身份全部来自真实登录，待审批申请由 02 票的
 * 真实提交入口准备，批准走真实 HTTP；状态、批准金额、两级预算占用、审批记录与预算流水
 * 直接核对迁移后的表。每笔批准必须在同一事务内完成，失败时申请仍待审批、两级占用与流水
 * 保持原值（规格 2.1、ADR 0016–0017）。
 *
 * <p>报价重核（7-6）、负责人自审标记（7-11）与并发竞争（6-5）的专项验收不在本票；本票只
 * 验证批准主路径、两级额度不足与重复/终态批准被拒。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationApprovalTest {

    private static final String PASSWORD = "ApplicationApproval!2026";

    private static final String OWNER_A_USERNAME = "approval-owner-a";

    private static final String MEMBER_A1_USERNAME = "approval-member-a1";

    private static final String OWNER_B_USERNAME = "approval-owner-b";

    private static final String MEMBER_B1_USERNAME = "approval-member-b1";

    private static final String UNJOINED_USERNAME = "approval-unjoined";

    private static final String TEAM_A_NAME = "批准团队A";

    private static final String TEAM_B_NAME = "批准团队B";

    /** 申请金额：与 03 票夹具同一口径，便于逐项对照两级占用。 */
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

    private Long ownerBId;

    private Long teamAId;

    private Long teamBId;

    private Long projectA1Id;

    private Long offerId;

    /** 同批夹具内已生成的方案数，用于来源链接唯一后缀。 */
    private int offerSequence;

    @BeforeEach
    void prepareAccountsTeamsAndOffer() throws Exception {
        cleanTables();

        ownerAId = register(OWNER_A_USERNAME);
        memberA1Id = register(MEMBER_A1_USERNAME);
        ownerBId = register(OWNER_B_USERNAME);
        register(MEMBER_B1_USERNAME);
        register(UNJOINED_USERNAME);

        teamAId = newTeam(TEAM_A_NAME, ownerAId);
        teamBId = newTeam(TEAM_B_NAME, ownerBId);
        projectA1Id = newProject("批准项目A1", teamAId);

        insertMembership(teamAId, memberA1Id);
        insertMembership(teamBId, accountId(MEMBER_B1_USERNAME));

        // 两级预算：默认都足以批准 1894.00；额度不足的用例在测试内改写上限。
        jdbcTemplate.update("""
                INSERT INTO team_budget (team_id, currency, total_budget)
                VALUES (?, 'CNY', 10000.00)
                """, teamAId);
        jdbcTemplate.update("""
                INSERT INTO project_budget (team_id, project_id, project_limit)
                VALUES (?, ?, 5000.00)
                """, teamAId, projectA1Id);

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
    void approvalOccupiesBothBudgetsAndWritesPairedTransactions() throws Exception {
        long applicationId = submitPendingApplication();

        // 所属团队负责人批准待审批申请：200，返回处理后的申请、审批记录与批准金额。
        HttpResponse<String> response = post(decisionPath(applicationId), decisionBody("APPROVE", null),
                login(OWNER_A_USERNAME));
        assertThat(response.statusCode()).as("批准应成功返回 200").isEqualTo(200);
        JsonNode data = dataOf(response);

        // 批准金额等于申请金额；申请转为已批准。
        assertThat(data.path("approvedAmount").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        JsonNode application = data.path("application");
        assertThat(application.path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(application.path("status").asText()).isEqualTo("APPROVED");
        assertThat(application.path("approvedAmount").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);

        // 审批记录：操作、审批人、批准金额与操作编号。
        JsonNode record = data.path("approvalRecord");
        assertThat(record.path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(record.path("action").asText()).isEqualTo("APPROVE");
        assertThat(record.path("approverAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(record.path("approvedAmount").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(record.path("operationNumber").asText()).isNotBlank();
        assertThat(record.path("ownerSelfReview").asBoolean()).isFalse();
        assertThat(record.path("recordedAt").asText()).isNotBlank();

        // 数据库：申请已批准且批准金额等于申请金额；审批记录一行。
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(recordColumn(applicationId, "action")).isEqualTo("APPROVE");
        assertThat(recordColumn(applicationId, "reason")).isNull();

        // 两级占用同额增加：团队与项目都只记入这一笔金额一次。
        assertThat(teamOccupiedBudget(teamAId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget(teamAId, projectA1Id)).isEqualByComparingTo(REQUESTED_AMOUNT);

        // 两条预算流水使用同一操作编号，预算对象分别为团队与项目；变动前后可复核。
        String operationNumber = record.path("operationNumber").asText();
        List<Map<String, Object>> transactions = budgetTransactionsOf(applicationId);
        assertThat(transactions).hasSize(2);
        assertThat(transactions).extracting(row -> row.get("budget_object"))
                .containsExactlyInAnyOrder("TEAM", "PROJECT");
        for (Map<String, Object> transaction : transactions) {
            assertThat(transaction.get("operation_no")).isEqualTo(operationNumber);
            assertThat(transaction.get("change_type")).isEqualTo("OCCUPY");
            assertThat(transaction.get("team_id")).isEqualTo(teamAId);
            assertThat(transaction.get("project_id")).isEqualTo(projectA1Id);
            assertThat(new BigDecimal(transaction.get("amount_before").toString()))
                    .isEqualByComparingTo("0.00");
            assertThat(new BigDecimal(transaction.get("amount_after").toString()))
                    .isEqualByComparingTo(REQUESTED_AMOUNT);
            assertThat(transaction.get("recorded_at")).isNotNull();
        }

        // 复用预算查询入口：负责人看到的两级占用与可用额度与实际占用一致。
        JsonNode teamBudget = dataOf(get("/api/v1/teams/" + teamAId + "/budget", login(OWNER_A_USERNAME)));
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("8106.00");
        JsonNode projectBudget = dataOf(get("/api/v1/teams/" + teamAId + "/projects/" + projectA1Id
                + "/budget", login(OWNER_A_USERNAME)));
        assertThat(projectBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectBudget.path("remainingLimit").decimalValue()).isEqualByComparingTo("3106.00");

        // 详情接口：已批准、批准金额与审批记录可回查。
        JsonNode detail = detailData(applicationId, login(MEMBER_A1_USERNAME));
        assertThat(detail.path("status").asText()).isEqualTo("APPROVED");
        assertThat(detail.path("approvedAmount").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(detail.path("approvalRecords")).hasSize(1);
        assertThat(detail.path("approvalRecords").get(0).path("action").asText()).isEqualTo("APPROVE");
        assertThat(detail.path("approvalRecords").get(0).path("operationNumber").asText())
                .isEqualTo(operationNumber);
    }

    @Test
    void teamBudgetShortfallIsCheckedBeforeProjectLimitAndLeavesEverythingUntouched() throws Exception {
        // 两级额度都不足：团队总预算 1000.00、项目上限 500.00，申请金额 1894.00。
        setLimits("1000.00", "500.00");
        long applicationId = submitPendingApplication();

        HttpResponse<String> response = post(decisionPath(applicationId), decisionBody("APPROVE", null),
                login(OWNER_A_USERNAME));

        // 团队可用预算先于项目剩余额度校验：错误原因指向团队额度。
        assertError(response, 409, "INSUFFICIENT_BUDGET");
        assertThat(messageOf(response)).contains("团队");

        // 申请仍待审批，批准金额未产生；两级占用与流水保持原值。
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(approvedAmountOf(applicationId)).isNull();
        assertThat(countOf("approval_record")).isZero();
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget(teamAId)).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget(teamAId, projectA1Id)).isEqualByComparingTo("0");
    }

    @Test
    void projectLimitShortfallKeepsApplicationPendingAndBudgetUntouched() throws Exception {
        // 团队额度足够、项目剩余额度不足：只有项目上限拦截。
        setLimits("10000.00", "1000.00");
        long applicationId = submitPendingApplication();

        HttpResponse<String> response = post(decisionPath(applicationId), decisionBody("APPROVE", null),
                login(OWNER_A_USERNAME));

        assertError(response, 409, "INSUFFICIENT_BUDGET");
        assertThat(messageOf(response)).contains("项目");
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(approvedAmountOf(applicationId)).isNull();
        assertThat(countOf("approval_record")).isZero();
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget(teamAId)).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget(teamAId, projectA1Id)).isEqualByComparingTo("0");
    }

    @Test
    void repeatedApprovalIsRefusedWithoutDoubleOccupation() throws Exception {
        long applicationId = submitPendingApplication();

        HttpResponse<String> first = post(decisionPath(applicationId), decisionBody("APPROVE", null),
                login(OWNER_A_USERNAME));
        assertThat(first.statusCode()).isEqualTo(200);
        String operationNumber = dataOf(first).path("approvalRecord").path("operationNumber").asText();

        // 已批准不是待审批：重复批准按 409 INVALID_TRANSITION 拒绝。
        assertError(post(decisionPath(applicationId), decisionBody("APPROVE", null), login(OWNER_A_USERNAME)),
                409, "INVALID_TRANSITION");

        // 状态、批准金额、审批记录、两级占用与流水都不再变化（不重复占用）。
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(teamOccupiedBudget(teamAId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget(teamAId, projectA1Id)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(budgetTransactionsOf(applicationId)).allSatisfy(transaction ->
                assertThat(transaction.get("operation_no")).isEqualTo(operationNumber));
    }

    @Test
    void rejectedApplicationCannotBeApproved() throws Exception {
        long applicationId = submitPendingApplication();

        // 先用 03 票的拒绝动作结束申请，保留已有拒绝分支。
        HttpResponse<String> rejection = post(decisionPath(applicationId),
                decisionBody("REJECT", "方案与项目需求不符"), login(OWNER_A_USERNAME));
        assertThat(rejection.statusCode()).isEqualTo(200);

        // 已拒绝为终态：批准按 409 INVALID_TRANSITION 拒绝，不产生占用与流水。
        assertError(post(decisionPath(applicationId), decisionBody("APPROVE", null), login(OWNER_A_USERNAME)),
                409, "INVALID_TRANSITION");
        assertThat(statusOf(applicationId)).isEqualTo("REJECTED");
        assertThat(approvedAmountOf(applicationId)).isNull();
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget(teamAId)).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget(teamAId, projectA1Id)).isEqualByComparingTo("0");
    }

    @Test
    void approvalReusesDecisionAccessGuard() throws Exception {
        long applicationId = submitPendingApplication();

        // 未登录 401；申请人本人不是负责人 403；其他团队负责人与无团队身份按不可见 404。
        assertError(post(decisionPath(applicationId), decisionBody("APPROVE", null), null),
                401, "AUTH_REQUIRED");
        assertError(post(decisionPath(applicationId), decisionBody("APPROVE", null),
                login(MEMBER_A1_USERNAME)), 403, "FORBIDDEN");
        assertError(post(decisionPath(applicationId), decisionBody("APPROVE", null),
                login(OWNER_B_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(decisionPath(applicationId), decisionBody("APPROVE", null),
                login(UNJOINED_USERNAME)), 404, "APPLICATION_NOT_FOUND");

        // 全部失败后申请仍待审批，无占用、无流水。
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget(teamAId)).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget(teamAId, projectA1Id)).isEqualByComparingTo("0");
    }

    // ---- 夹具 ----

    /** 用 02 票的真实提交入口准备一笔待审批申请，返回申请编号。 */
    private long submitPendingApplication() throws Exception {
        HttpResponse<String> response = post(submissionPath(teamAId),
                submissionBody(projectA1Id, offerId, REQUESTED_AMOUNT, RENTAL_DURATION_HOURS),
                login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("提交夹具应成功返回 201").isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
    }

    /** 改写两级额度，用于制造额度不足；占用仍从零开始。 */
    private void setLimits(String teamTotalBudget, String projectLimit) {
        jdbcTemplate.update("UPDATE team_budget SET total_budget = ? WHERE team_id = ?",
                new BigDecimal(teamTotalBudget), teamAId);
        jdbcTemplate.update("UPDATE project_budget SET project_limit = ? WHERE team_id = ? AND project_id = ?",
                new BigDecimal(projectLimit), teamAId, projectA1Id);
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

    /** 写入一条按卡计费的完整报价（有固定费用与必收项），返回方案编号。 */
    private long insertOfferWithQuote(BigDecimal unitPrice, BigDecimal fixedFee, BigDecimal mandatoryFee,
                                      String currency) {
        int seq = ++offerSequence;
        String platformSource = "https://approval-platform.example/seq-" + seq;
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('批准平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/approval-a100-" + seq;
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://approval-platform.example/a100-8-" + seq;
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, 'https://approval-platform.example/a100-8/order',
                        'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId, offerSource);
        long offer = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class, offerSource);
        // 核验时间取当前时刻附近，到期时间留足余量，避免测试随日期推移因报价过期而失败。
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

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    private BigDecimal teamOccupiedBudget(long teamId) {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM team_budget WHERE team_id = ?", BigDecimal.class, teamId);
    }

    private BigDecimal projectOccupiedBudget(long teamId, long projectId) {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM project_budget WHERE team_id = ? AND project_id = ?",
                BigDecimal.class, teamId, projectId);
    }

    private List<Map<String, Object>> budgetTransactionsOf(long applicationId) {
        return jdbcTemplate.queryForList("""
                SELECT operation_no, team_id, project_id, compute_application_id, budget_object,
                       change_type, amount_before, amount_after, recorded_at
                FROM budget_transaction
                WHERE compute_application_id = ?
                """, applicationId);
    }

    private String statusOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM compute_application WHERE id = ?", String.class, applicationId);
    }

    private BigDecimal approvedAmountOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT approved_amount FROM compute_application WHERE id = ?", BigDecimal.class, applicationId);
    }

    private String recordColumn(long applicationId, String column) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM approval_record WHERE application_id = ?",
                String.class, applicationId);
    }

    private long countOf(String table) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return count == null ? 0L : count;
    }

    // ---- HTTP ----

    private String submissionPath(long teamId) {
        return "/api/v1/teams/" + teamId + "/applications";
    }

    private String decisionPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/decisions";
    }

    private String submissionBody(Long projectId, Long offerId, String requestedAmount, String durationHours)
            throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("projectId", String.valueOf(projectId));
        body.put("offerId", String.valueOf(offerId));
        body.put("requestedAmount", requestedAmount);
        body.put("rentalDurationHours", durationHours);
        return objectMapper.writeValueAsString(body);
    }

    private String decisionBody(String action, String reason) throws Exception {
        Map<String, String> body = new HashMap<>();
        if (action != null) {
            body.put("action", action);
        }
        if (reason != null) {
            body.put("reason", reason);
        }
        return objectMapper.writeValueAsString(body);
    }

    private JsonNode dataOf(HttpResponse<String> response) throws Exception {
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        return body.path("data");
    }

    private void assertError(HttpResponse<String> response, int expectedStatus, String expectedCode)
            throws Exception {
        assertThat(response.statusCode()).isEqualTo(expectedStatus);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(expectedCode);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private String messageOf(HttpResponse<String> response) throws Exception {
        return objectMapper.readTree(response.body()).path("message").asText();
    }

    private JsonNode detailData(long applicationId, String sessionId) throws Exception {
        HttpResponse<String> response = get("/api/v1/applications/" + applicationId, sessionId);
        assertThat(response.statusCode()).as("申请详情应成功").isEqualTo(200);
        return dataOf(response);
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
        return extractSessionId(response);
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
