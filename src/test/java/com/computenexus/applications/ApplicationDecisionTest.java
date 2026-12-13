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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 03 票验收：拒绝待审批申请。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移。身份一律来自真实登录；申请按 02 票的真实
 * HTTP 提交入口准备（待审批状态由真实提交产生），拒绝走真实 HTTP；审批记录、申请状态与
 * 两级预算占用直接核对迁移后的表。越权、重复拒绝与终态流转被拒均核对无部分写入。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationDecisionTest {

    private static final String PASSWORD = "ApplicationDecision!2026";

    private static final String OWNER_A_USERNAME = "decision-owner-a";

    private static final String MEMBER_A1_USERNAME = "decision-member-a1";

    private static final String OWNER_B_USERNAME = "decision-owner-b";

    private static final String MEMBER_B1_USERNAME = "decision-member-b1";

    private static final String UNJOINED_USERNAME = "decision-unjoined";

    private static final String TEAM_A_NAME = "拒绝团队A";

    private static final String TEAM_B_NAME = "拒绝团队B";

    /**
     * 报价核验时间：按运行时刻派生，提交夹具按它断言。
     *
     * <p>原先为固定日期，到期时间在票面完成后的某个日期之后即成为历史报价，使夹具与全量测试
     * 在未来某天必然转红；改为按运行时刻派生后夹具与运行日无关（04 票发现并修正）。
     */
    private static final LocalDateTime VERIFIED_AT = LocalDateTime.now().minusDays(1).withNano(0);

    /** 报价到期时间：晚于测试运行时刻，保证提交与重提时报价有效。 */
    private static final LocalDateTime EXPIRES_AT = LocalDateTime.now().plusDays(7).withNano(0);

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
        projectA1Id = newProject("拒绝项目A1", teamAId);

        insertMembership(teamAId, memberA1Id);
        insertMembership(teamBId, accountId(MEMBER_B1_USERNAME));

        // 两级预算：团队与项目占用都从零开始，拒绝后必须保持原值。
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
    void teamOwnerRejectsPendingApplicationAndDetailShowsRejectedWithReason() throws Exception {
        long applicationId = submitPendingApplication();

        BigDecimal teamOccupiedBefore = teamOccupiedBudget();
        BigDecimal projectOccupiedBefore = projectOccupiedBudget();

        // 所属团队负责人拒绝待审批申请：200，返回处理后的申请、审批记录与批准金额。
        HttpResponse<String> response = post(decisionPath(applicationId),
                decisionBody("REJECT", "额度优先保障更紧急的项目"), login(OWNER_A_USERNAME));
        assertThat(response.statusCode()).as("拒绝应成功返回 200").isEqualTo(200);
        JsonNode data = dataOf(response);

        // 处理后的申请：已拒绝，批准金额仍未产生。
        JsonNode application = data.path("application");
        assertThat(application.path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(application.path("status").asText()).isEqualTo("REJECTED");
        assertThat(application.path("approvedAmount").isMissingNode()).isTrue();
        assertThat(data.path("approvedAmount").isMissingNode()).as("拒绝不产生批准金额").isTrue();

        // 审批记录：操作、审批人、原因、操作编号与负责人自审标记。
        JsonNode record = data.path("approvalRecord");
        assertThat(record.path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(record.path("action").asText()).isEqualTo("REJECT");
        assertThat(record.path("approverAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(record.path("reason").asText()).isEqualTo("额度优先保障更紧急的项目");
        assertThat(record.path("operationNumber").asText()).isNotBlank();
        assertThat(record.path("ownerSelfReview").asBoolean()).as("审批人不是申请人").isFalse();
        assertThat(record.path("approvedAmount").isMissingNode()).isTrue();
        assertThat(record.path("recordedAt").asText()).isNotBlank();

        // 数据库：申请转为已拒绝，批准金额保持空；审批记录落一行。
        assertThat(statusOf(applicationId)).isEqualTo("REJECTED");
        assertThat(approvedAmountOf(applicationId)).isNull();
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(recordColumn(applicationId, "action")).isEqualTo("REJECT");
        assertThat(recordColumn(applicationId, "reason")).isEqualTo("额度优先保障更紧急的项目");
        assertThat(recordColumn(applicationId, "approver_account_id")).isEqualTo(String.valueOf(ownerAId));
        assertThat(recordColumn(applicationId, "owner_self_review")).isEqualTo("FALSE");
        assertThat(recordColumn(applicationId, "operation_no")).isNotBlank();

        // 两级预算占用保持原值：拒绝不占用也不释放（规格 2.1：拒绝时预算保持原值）。
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(teamOccupiedBefore);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(projectOccupiedBefore);

        // 复用详情接口展示审批记录：负责人与申请人各读一次，内容一致。
        JsonNode ownerDetail = detailData(applicationId, login(OWNER_A_USERNAME));
        assertThat(ownerDetail.path("status").asText()).isEqualTo("REJECTED");
        JsonNode ownerRecords = ownerDetail.path("approvalRecords");
        assertThat(ownerRecords).hasSize(1);
        assertThat(ownerRecords.get(0).path("action").asText()).isEqualTo("REJECT");
        assertThat(ownerRecords.get(0).path("reason").asText()).isEqualTo("额度优先保障更紧急的项目");
        assertThat(ownerRecords.get(0).path("approverAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(ownerRecords.get(0).path("operationNumber").asText())
                .isEqualTo(record.path("operationNumber").asText());

        JsonNode memberDetail = detailData(applicationId, login(MEMBER_A1_USERNAME));
        assertThat(memberDetail.path("status").asText()).isEqualTo("REJECTED");
        assertThat(memberDetail.path("approvalRecords").get(0).path("reason").asText())
                .isEqualTo("额度优先保障更紧急的项目");
    }

    @Test
    void teamOwnerSelfRejectOwnApplicationMarksSelfReview() throws Exception {
        // 负责人提交本人申请（规格第 1 节：负责人可发起本人申请），随后拒绝。
        HttpResponse<String> submitted = post(submissionPath(teamAId),
                submissionBody(projectA1Id, offerId, "500.00", "12"), login(OWNER_A_USERNAME));
        assertThat(submitted.statusCode()).isEqualTo(201);
        long applicationId = dataOf(submitted).path("applicationId").asLong();

        HttpResponse<String> response = post(decisionPath(applicationId),
                decisionBody("REJECT", "方案卡数与项目需求不符"), login(OWNER_A_USERNAME));
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode record = dataOf(response).path("approvalRecord");
        assertThat(record.path("ownerSelfReview").asBoolean())
                .as("负责人处理本人申请应记负责人自审").isTrue();
        assertThat(statusOf(applicationId)).isEqualTo("REJECTED");
    }

    @Test
    void rejectionGuardsKeepApplicationAndApprovalRecordUnchanged() throws Exception {
        long applicationId = submitPendingApplication();

        // 未登录：401。
        assertError(post(decisionPath(applicationId), decisionBody("REJECT", "未登录拒绝"), null),
                401, "AUTH_REQUIRED");

        // 申请人本人不是负责人：可见但无审批权限，403。
        assertError(post(decisionPath(applicationId), decisionBody("REJECT", "本人拒绝"), login(MEMBER_A1_USERNAME)),
                403, "FORBIDDEN");

        // 其他团队负责人：申请不可见，按 404 处理，不泄露存在性。
        assertError(post(decisionPath(applicationId), decisionBody("REJECT", "跨团队拒绝"), login(OWNER_B_USERNAME)),
                404, "APPLICATION_NOT_FOUND");

        // 无团队身份账号：同样按不可见处理。
        assertError(post(decisionPath(applicationId), decisionBody("REJECT", "无关账号拒绝"), login(UNJOINED_USERNAME)),
                404, "APPLICATION_NOT_FOUND");

        // 动作取值：APPROVE 与 RETURN 属 7-4、7-5 的分支，本票返回 422 不触碰状态。
        assertError(post(decisionPath(applicationId), decisionBody("APPROVE", null), login(OWNER_A_USERNAME)),
                422, "INVALID_INPUT");
        assertError(post(decisionPath(applicationId), decisionBody("RETURN", null), login(OWNER_A_USERNAME)),
                422, "INVALID_INPUT");
        // 未知动作与缺失动作：422。
        assertError(post(decisionPath(applicationId), decisionBody("CLOSE", "未知动作"), login(OWNER_A_USERNAME)),
                422, "INVALID_INPUT");
        assertError(post(decisionPath(applicationId), "{\"reason\":\"缺动作\"}", login(OWNER_A_USERNAME)),
                422, "INVALID_INPUT");

        // 拒绝原因必填：缺失、空白都按 422。
        assertError(post(decisionPath(applicationId), decisionBody("REJECT", null), login(OWNER_A_USERNAME)),
                422, "INVALID_INPUT");
        assertError(post(decisionPath(applicationId), decisionBody("REJECT", "   "), login(OWNER_A_USERNAME)),
                422, "INVALID_INPUT");
        // 申请编号非法：与详情接口同口径，按不可见返回 404。
        assertError(post("/api/v1/applications/abc/decisions", decisionBody("REJECT", "编号非法"),
                login(OWNER_A_USERNAME)), 404, "APPLICATION_NOT_FOUND");

        // 以上全部失败：申请保持待审批，审批记录零写入，两级预算占用不变。
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(countOf("approval_record")).isZero();
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");
    }

    @Test
    void repeatedRejectionOnTerminalStateIsRefused() throws Exception {
        long applicationId = submitPendingApplication();

        HttpResponse<String> first = post(decisionPath(applicationId),
                decisionBody("REJECT", "首次拒绝"), login(OWNER_A_USERNAME));
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(statusOf(applicationId)).isEqualTo("REJECTED");

        // 已拒绝是终态：重复拒绝按 409 INVALID_TRANSITION 拒绝，状态与审批记录不再变化。
        assertError(post(decisionPath(applicationId), decisionBody("REJECT", "重复拒绝"), login(OWNER_A_USERNAME)),
                409, "INVALID_TRANSITION");
        // 同一共享状态校验：已拒绝终态不能被批准动作流转（7-5 用真实批准请求复验）。
        assertError(post(decisionPath(applicationId), decisionBody("APPROVE", null), login(OWNER_A_USERNAME)),
                409, "INVALID_TRANSITION");
        assertThat(statusOf(applicationId)).isEqualTo("REJECTED");
        assertThat(countOf("approval_record")).as("重复拒绝不追加审批记录").isEqualTo(1);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");
    }

    // ---- 夹具 ----

    /** 用 02 票的真实提交入口准备一笔待审批申请，返回申请编号。 */
    private long submitPendingApplication() throws Exception {
        HttpResponse<String> response = post(submissionPath(teamAId),
                submissionBody(projectA1Id, offerId, "1894.00", "24"), login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("提交夹具应成功返回 201").isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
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
        String platformSource = "https://decision-platform.example/seq-" + seq;
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours)
                VALUES ('拒绝平台', ?, 24)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/decision-a100-" + seq;
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://decision-platform.example/a100-8-" + seq;
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, 'https://decision-platform.example/a100-8/order',
                        'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId, offerSource);
        long offer = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class, offerSource);
        jdbcTemplate.update("""
                INSERT INTO reference_quote
                    (offer_id, source_url, currency, billing_mode, unit_price, fixed_fee,
                     billing_quantity, mandatory_fee, verified_at, expires_at)
                VALUES (?, ?, ?, 'PER_GPU_HOUR',
                        ?, ?, 8.0000, ?, ?, ?)
                """, offer, offerSource + "/quote", currency, unitPrice, fixedFee, mandatoryFee,
                Timestamp.valueOf(VERIFIED_AT), Timestamp.valueOf(EXPIRES_AT));
        return offer;
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    private BigDecimal teamOccupiedBudget() {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM team_budget WHERE team_id = ?", BigDecimal.class, teamAId);
    }

    private BigDecimal projectOccupiedBudget() {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM project_budget WHERE team_id = ? AND project_id = ?",
                BigDecimal.class, teamAId, projectA1Id);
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
