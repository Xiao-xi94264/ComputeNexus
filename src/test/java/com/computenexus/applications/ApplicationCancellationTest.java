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
 * 07 票验收：申请人在未批准状态下取消本人的算力申请。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移。身份一律来自真实登录；申请按 02 票的真实
 * HTTP 提交入口准备为待审批，待修改状态走 03 票的真实退回入口，取消走本票的真实 POST 入口。
 * 取消结果、取消记录与两级预算占用直接核对迁移后的表；越权、缺失原因、非法状态与重复取消
 * 被拒后核对零新增记录、状态与预算无部分更新。
 *
 * <p>报价时间由运行时刻派生，避免固定到期时间在票面完成后失效。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationCancellationTest {

    private static final String PASSWORD = "ApplicationCancel!2026";

    private static final String OWNER_A_USERNAME = "cancel-owner-a";

    private static final String MEMBER_A1_USERNAME = "cancel-member-a1";

    private static final String MEMBER_A2_USERNAME = "cancel-member-a2";

    private static final String OWNER_B_USERNAME = "cancel-owner-b";

    private static final String UNJOINED_USERNAME = "cancel-unjoined";

    private static final String TEAM_A_NAME = "取消团队A";

    private static final String TEAM_B_NAME = "取消团队B";

    /** 取消原因：取消记录与详情接口按它核对可回查。 */
    private static final String CANCEL_REASON = "项目档期取消，本次不再租用";

    /** 退回原因：待修改分支的前置动作。 */
    private static final String RETURN_REASON = "卡数与项目需求不符，请改回 4 卡方案后重提";

    /** 报价核验时间：按运行时刻派生，保证任意运行日都能作为有效报价使用。 */
    private static final LocalDateTime VERIFIED_AT = LocalDateTime.now().minusDays(1).withNano(0);

    /** 报价到期时间：晚于测试运行时刻，保证提交时报价有效。 */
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

    private Long memberA2Id;

    private Long ownerBId;

    private Long teamAId;

    private Long projectA1Id;

    /** 提交时使用的方案：8 卡，按卡计费 9.50，申请 1894.00。 */
    private Long originalOfferId;

    /** 同批夹具内已生成的方案数，用于来源链接唯一后缀。 */
    private int offerSequence;

    @BeforeEach
    void prepareAccountsTeamsAndBudget() throws Exception {
        cleanTables();

        ownerAId = register(OWNER_A_USERNAME);
        memberA1Id = register(MEMBER_A1_USERNAME);
        memberA2Id = register(MEMBER_A2_USERNAME);
        ownerBId = register(OWNER_B_USERNAME);
        register(UNJOINED_USERNAME);

        teamAId = newTeam(TEAM_A_NAME, ownerAId);
        newTeam(TEAM_B_NAME, ownerBId);
        projectA1Id = newProject("取消项目A1", teamAId);

        insertMembership(teamAId, memberA1Id);
        insertMembership(teamAId, memberA2Id);

        // 两级预算：占用均从零开始，未批准申请的取消不得产生占用或释放。
        jdbcTemplate.update("""
                INSERT INTO team_budget (team_id, currency, total_budget)
                VALUES (?, 'CNY', 10000.00)
                """, teamAId);
        jdbcTemplate.update("""
                INSERT INTO project_budget (team_id, project_id, project_limit)
                VALUES (?, ?, 5000.00)
                """, teamAId, projectA1Id);

        originalOfferId = insertOffer("取消平台一", 8, new BigDecimal("9.50"), new BigDecimal("50.00"),
                new BigDecimal("20.00"), "CNY", VERIFIED_AT, EXPIRES_AT);
    }

    @AfterEach
    void cleanTables() {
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
    void applicantCancelsPendingApprovalApplicationWithRecordAndZeroRelease() throws Exception {
        long applicationId = submitPendingApplication();
        Timestamp recordedAtBefore = recordedAtOf(applicationId);

        HttpResponse<String> cancelled = post(cancellationPath(applicationId),
                cancellationBody(CANCEL_REASON), login(MEMBER_A1_USERNAME));
        assertThat(cancelled.statusCode()).as("待审批申请由本人取消应返回 200").isEqualTo(200);
        JsonNode cancelledData = dataOf(cancelled);

        // 响应：原编号保留，状态已取消，释放额度为零，取消记录可回查。
        JsonNode cancelledApplication = cancelledData.path("application");
        assertThat(cancelledApplication.path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(cancelledApplication.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelledApplication.path("applicantAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(cancelledApplication.path("approvedAmount").isMissingNode()).isTrue();
        assertThat(cancelledData.path("releasedAmount").decimalValue())
                .as("未批准申请原先没有占用，释放额度为零").isEqualByComparingTo("0.00");
        JsonNode record = cancelledData.path("cancellationRecord");
        assertThat(record.path("action").asText()).isEqualTo("CANCEL");
        assertThat(record.path("reason").asText()).isEqualTo(CANCEL_REASON);
        assertThat(record.path("approverAccountId").asLong()).as("取消记录的办理人为原申请人")
                .isEqualTo(memberA1Id);
        assertThat(record.path("ownerSelfReview").asBoolean())
                .as("申请人取消不是负责人自审").isFalse();
        assertThat(record.path("approvedAmount").isMissingNode()).isTrue();
        assertThat(record.path("operationNumber").asText()).isNotBlank();

        // 数据库：同一行沿用原编号，状态已取消；方案、金额、时长与记录时间都不因取消改写。
        assertThat(countOf("compute_application")).isEqualTo(1);
        assertThat(statusOf(applicationId)).isEqualTo("CANCELLED");
        assertThat(approvedAmountOf(applicationId)).isNull();
        assertThat(offerIdOf(applicationId)).isEqualTo(originalOfferId);
        assertThat(requestedAmountOf(applicationId)).isEqualByComparingTo("1894.00");
        assertThat(rentalDurationOf(applicationId)).isEqualByComparingTo("24");
        assertThat(applicantOf(applicationId)).isEqualTo(memberA1Id);
        assertThat(recordedAtOf(applicationId)).isEqualTo(recordedAtBefore);

        // 数据库：取消记录一行，原因、办理人、自审标记与批准金额逐列核对。
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(recordColumn(applicationId, "action")).isEqualTo("CANCEL");
        assertThat(recordColumn(applicationId, "reason")).isEqualTo(CANCEL_REASON);
        assertThat(recordColumn(applicationId, "approver_account_id")).isEqualTo(String.valueOf(memberA1Id));
        assertThat(recordColumn(applicationId, "owner_self_review")).isEqualTo("FALSE");
        assertThat(recordColumn(applicationId, "approved_amount")).isNull();

        // 预算：未批准申请取消不占用也不释放，且不产生预算流水。
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(countOf("budget_transaction")).isZero();
        // 快照：取消不改写提交时的那一版。
        assertThat(snapshotCount(applicationId)).isEqualTo(1);

        // 详情接口：申请人读到已取消与取消记录（原因可回查）。
        JsonNode detail = detailData(applicationId, login(MEMBER_A1_USERNAME));
        assertThat(detail.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(detail.path("snapshot").path("revision").asInt()).isEqualTo(1);
        assertThat(detail.path("approvalRecords")).hasSize(1);
        assertThat(detail.path("approvalRecords").get(0).path("action").asText()).isEqualTo("CANCEL");
        assertThat(detail.path("approvalRecords").get(0).path("reason").asText()).isEqualTo(CANCEL_REASON);
    }

    @Test
    void applicantCancelsPendingRevisionApplicationAndKeepsReturnRecord() throws Exception {
        long applicationId = submitPendingApplication();
        returnForRevision(applicationId);

        HttpResponse<String> cancelled = post(cancellationPath(applicationId),
                cancellationBody(CANCEL_REASON), login(MEMBER_A1_USERNAME));
        assertThat(cancelled.statusCode()).as("待修改申请由本人取消应返回 200").isEqualTo(200);
        JsonNode cancelledData = dataOf(cancelled);
        assertThat(cancelledData.path("application").path("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelledData.path("releasedAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(cancelledData.path("cancellationRecord").path("action").asText()).isEqualTo("CANCEL");

        assertThat(statusOf(applicationId)).isEqualTo("CANCELLED");
        assertThat(countOf("approval_record")).isEqualTo(2);
        assertThat(recordColumnOfAction(applicationId, "RETURN", "reason")).isEqualTo(RETURN_REASON);
        assertThat(recordColumnOfAction(applicationId, "CANCEL", "reason")).isEqualTo(CANCEL_REASON);
        assertThat(snapshotCount(applicationId)).isEqualTo(1);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(countOf("budget_transaction")).isZero();

        JsonNode detail = detailData(applicationId, login(MEMBER_A1_USERNAME));
        assertThat(detail.path("approvalRecords")).hasSize(2);
        assertThat(detail.path("approvalRecords").get(0).path("action").asText()).isEqualTo("RETURN");
        assertThat(detail.path("approvalRecords").get(1).path("action").asText()).isEqualTo("CANCEL");
    }

    @Test
    void cancellationRejectsOtherAccountsMissingReasonAndUnknownIds() throws Exception {
        long applicationId = submitPendingApplication();

        // 未登录：401。
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON), null),
                401, "AUTH_REQUIRED");
        // 所属团队负责人可见但不是原申请人：403（负责人不能代他人取消未批准申请）。
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON),
                login(OWNER_A_USERNAME)), 403, "FORBIDDEN");
        // 同团队其他成员看不到他人申请：按不可见 404 处理。
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON),
                login(MEMBER_A2_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        // 其他团队负责人与无团队身份账号：同样 404。
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON),
                login(OWNER_B_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON),
                login(UNJOINED_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        // 申请编号不存在或非法：与详情接口同口径 404。
        assertError(post(cancellationPath(999999L), cancellationBody(CANCEL_REASON),
                login(MEMBER_A1_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post("/api/v1/applications/abc/cancellation", cancellationBody(CANCEL_REASON),
                login(MEMBER_A1_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        // 取消原因必填：缺失、空白与空请求体都按 422。
        assertError(post(cancellationPath(applicationId), cancellationBody(null),
                login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(post(cancellationPath(applicationId), cancellationBody("   "),
                login(MEMBER_A1_USERNAME)), 422, "INVALID_INPUT");
        assertError(post(cancellationPath(applicationId), "", login(MEMBER_A1_USERNAME)),
                422, "INVALID_INPUT");

        // 以上全部失败：仍待审批，无取消记录、无预算流水、两级占用不变。
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(countOf("approval_record")).isZero();
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");
    }

    @Test
    void repeatedCancellationAndTerminalOrApprovedStatusAreRefusedWithoutNewRecord() throws Exception {
        long applicationId = submitPendingApplication();

        HttpResponse<String> first = post(cancellationPath(applicationId),
                cancellationBody(CANCEL_REASON), login(MEMBER_A1_USERNAME));
        assertThat(first.statusCode()).isEqualTo(200);

        // 重复取消：状态谓词拦住第二次写入，审批记录不追加。
        assertError(post(cancellationPath(applicationId), cancellationBody("再次取消"),
                login(MEMBER_A1_USERNAME)), 409, "INVALID_TRANSITION");
        assertThat(statusOf(applicationId)).isEqualTo("CANCELLED");
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(recordColumn(applicationId, "reason")).isEqualTo(CANCEL_REASON);

        // 已拒绝为终态：取消按 409 拒绝，不追加记录。
        long rejectedId = submitPendingApplication();
        assertThat(post(decisionPath(rejectedId), decisionBody("REJECT", "方案与项目需求不符"),
                login(OWNER_A_USERNAME)).statusCode()).isEqualTo(200);
        assertError(post(cancellationPath(rejectedId), cancellationBody(CANCEL_REASON),
                login(MEMBER_A1_USERNAME)), 409, "INVALID_TRANSITION");
        assertThat(statusOf(rejectedId)).isEqualTo("REJECTED");

        // 已批准对原申请人不开放取消（7-8 起改由所属团队负责人办理）：仍为 409，且不释放占用。
        long approvedId = submitPendingApplication();
        assertThat(post(decisionPath(approvedId), decisionBody("APPROVE", null),
                login(OWNER_A_USERNAME)).statusCode()).isEqualTo(200);
        BigDecimal teamOccupiedAfterApproval = teamOccupiedBudget();
        BigDecimal projectOccupiedAfterApproval = projectOccupiedBudget();
        assertError(post(cancellationPath(approvedId), cancellationBody(CANCEL_REASON),
                login(MEMBER_A1_USERNAME)), 409, "INVALID_TRANSITION");
        assertThat(statusOf(approvedId)).isEqualTo("APPROVED");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(teamOccupiedAfterApproval);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(projectOccupiedAfterApproval);

        // 三笔申请各只有各自的动作记录：取消 1、拒绝 1、批准 1，未产生取消释放流水。
        assertThat(countOf("approval_record")).isEqualTo(3);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
    }

    @Test
    void applicantWithoutActiveMembershipCannotCancel() throws Exception {
        long applicationId = submitPendingApplication();

        // 成员关系失效：原申请人与申请不再有查看关系，取消按不可见 404 拒绝（与详情同口径）。
        jdbcTemplate.update("UPDATE team_membership SET status = 'REMOVED' WHERE team_id = ? AND account_id = ?",
                teamAId, memberA1Id);

        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON),
                login(MEMBER_A1_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(countOf("approval_record")).isZero();
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");
    }

    // ---- 夹具 ----

    /** 用 02 票的真实提交入口准备一笔待审批申请（8 卡方案，24 小时，申请 1894.00），返回编号。 */
    private long submitPendingApplication() throws Exception {
        HttpResponse<String> response = post("/api/v1/teams/" + teamAId + "/applications",
                submissionBody(projectA1Id, originalOfferId, "1894.00", "24"), login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("提交夹具应成功返回 201").isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
    }

    /** 用 03 票的真实决策入口把申请退回为待修改。 */
    private void returnForRevision(long applicationId) throws Exception {
        HttpResponse<String> response = post(decisionPath(applicationId),
                decisionBody("RETURN", RETURN_REASON), login(OWNER_A_USERNAME));
        assertThat(response.statusCode()).as("退回夹具应成功返回 200").isEqualTo(200);
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_REVISION");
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
    private long insertOffer(String platformName, int gpuCount, BigDecimal unitPrice, BigDecimal fixedFee,
                             BigDecimal mandatoryFee, String currency, LocalDateTime verifiedAt,
                             LocalDateTime expiresAt) {
        int seq = ++offerSequence;
        String platformSource = "https://cancel-platform.example/" + platformName + "-" + seq;
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES (?, ?, 24, TRUE)
                """, platformName, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/cancel-a100-" + seq;
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://cancel-platform.example/offer-" + gpuCount + "-" + seq;
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, ?, ?, ?, ?, 'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId, gpuCount, gpuCount + " x 32 vCPU / 256GB", offerSource,
                offerSource + "/order");
        long offer = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class, offerSource);
        jdbcTemplate.update("""
                INSERT INTO reference_quote
                    (offer_id, source_url, currency, billing_mode, unit_price, fixed_fee,
                     billing_quantity, mandatory_fee, verified_at, expires_at)
                VALUES (?, ?, ?, 'PER_GPU_HOUR', ?, ?, ?, ?, ?, ?)
                """, offer, offerSource + "/quote", currency, unitPrice, fixedFee,
                BigDecimal.valueOf(gpuCount).setScale(4), mandatoryFee,
                Timestamp.valueOf(verifiedAt), Timestamp.valueOf(expiresAt));
        return offer;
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

    private Long offerIdOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT offer_id FROM compute_application WHERE id = ?", Long.class, applicationId);
    }

    private Long applicantOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT applicant_account_id FROM compute_application WHERE id = ?", Long.class, applicationId);
    }

    private BigDecimal requestedAmountOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT requested_amount FROM compute_application WHERE id = ?", BigDecimal.class, applicationId);
    }

    private BigDecimal rentalDurationOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT rental_duration_hours FROM compute_application WHERE id = ?", BigDecimal.class, applicationId);
    }

    private BigDecimal approvedAmountOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT approved_amount FROM compute_application WHERE id = ?", BigDecimal.class, applicationId);
    }

    private Timestamp recordedAtOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT recorded_at FROM compute_application WHERE id = ?", Timestamp.class, applicationId);
    }

    private long snapshotCount(long applicationId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM application_snapshot WHERE application_id = ?", Long.class, applicationId);
        return count == null ? 0L : count;
    }

    private String recordColumn(long applicationId, String column) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM approval_record WHERE application_id = ?",
                String.class, applicationId);
    }

    /** 按动作取该申请的某一列，用于同一申请先后出现退回与取消两条记录时分别核对。 */
    private String recordColumnOfAction(long applicationId, String action, String column) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM approval_record WHERE application_id = ? AND action = ?",
                String.class, applicationId, action);
    }

    private long countOf(String table) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return count == null ? 0L : count;
    }

    // ---- HTTP ----

    private String decisionPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/decisions";
    }

    private String cancellationPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/cancellation";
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

    private String cancellationBody(String reason) throws Exception {
        Map<String, String> body = new HashMap<>();
        if (reason != null) {
            body.put("reason", reason);
        }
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
        return send(HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody)), sessionId);
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(url(path))).GET(), sessionId);
    }

    private HttpResponse<String> send(HttpRequest.Builder builder, String sessionId) throws Exception {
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
