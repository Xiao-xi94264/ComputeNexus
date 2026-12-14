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
 * 11 票验收：审批负责人本人申请并标记自审（ADR 0003）。
 *
 * <p>真实内嵌容器 + 真实 H2 + Flyway 迁移，身份全部来自真实登录。负责人用本人账号经真实
 * 提交入口提交申请，再用同一账号经真实决策入口批准本人申请，核对：
 * <ul>
 *   <li>自审与审批普通成员申请共用同一套报价与两级额度校验：提交沿用同一有效报价校验，
 *       批准后金额等于申请金额，团队与项目占用同额各记一次，流水成对；额度不足时自审与
 *       普通审批在同一处按同一原因拦截，且无任何占用或流水；</li>
 *   <li>详情回查能看到申请人、审批人及负责人自审标记；审批他人申请时标记为假。</li>
 * </ul>
 *
 * <p>本票不新增自审入口：7-5 已按「审批人等于申请人」写入 {@code ownerSelfReview}，
 * 本类只补齐自审的验收证据，不改动实现。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationOwnerSelfApprovalTest {

    private static final String PASSWORD = "OwnerSelfApproval!2026";

    private static final String OWNER_USERNAME = "self-approval-owner";

    private static final String MEMBER_USERNAME = "self-approval-member";

    private static final String TEAM_NAME = "自审团队A";

    private static final String PROJECT_NAME = "自审项目A1";

    /** 申请金额：8 卡 × 9.50/卡时 × 24 小时 + 固定 50.00 + 必收 20.00 = 1894.00。 */
    private static final String REQUESTED_AMOUNT = "1894.00";

    private static final String RENTAL_DURATION_HOURS = "24";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private Long ownerId;

    private Long memberId;

    private Long teamId;

    private Long projectId;

    private Long offerId;

    private int offerSequence;

    @BeforeEach
    void prepareAccountsTeamAndOffer() throws Exception {
        cleanTables();

        ownerId = register(OWNER_USERNAME);
        memberId = register(MEMBER_USERNAME);

        teamId = newTeam(TEAM_NAME, ownerId);
        projectId = newProject(PROJECT_NAME, teamId);

        // 负责人身份来自团队归属，不要求成员关系；普通成员由成员关系取得提交权限。
        insertMembership(teamId, memberId);

        jdbcTemplate.update("""
                INSERT INTO team_budget (team_id, currency, total_budget)
                VALUES (?, 'CNY', 10000.00)
                """, teamId);
        jdbcTemplate.update("""
                INSERT INTO project_budget (team_id, project_id, project_limit)
                VALUES (?, ?, 5000.00)
                """, teamId, projectId);

        offerId = insertOfferWithQuote(LocalDateTime.now().minusHours(1), LocalDateTime.now().plusDays(7));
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
    void ownerSubmitsAndApprovesOwnApplicationWithSelfReviewAndSameBudgetOccupation() throws Exception {
        String ownerSession = login(OWNER_USERNAME);

        // 负责人本人提交：201，申请人是本人，快照保存同一份有效报价（报价校验未因其身份放行）。
        HttpResponse<String> submission = post(submissionPath(teamId),
                submissionBody(projectId, offerId, REQUESTED_AMOUNT, RENTAL_DURATION_HOURS), ownerSession);
        assertThat(submission.statusCode()).as("负责人提交本人申请应成功返回 201").isEqualTo(201);
        JsonNode submitted = dataOf(submission);
        long applicationId = submitted.path("applicationId").asLong();
        assertThat(submitted.path("applicantAccountId").asLong()).isEqualTo(ownerId);
        assertThat(submitted.path("applicantUsername").asText()).isEqualTo(OWNER_USERNAME);
        assertThat(submitted.path("handlerAccountId").asLong()).isEqualTo(ownerId);
        assertThat(submitted.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(submitted.path("snapshot").path("offerId").asLong()).isEqualTo(offerId);
        assertThat(submitted.path("snapshot").path("verifiedAt").asText()).isNotBlank();

        // 同一账号批准本人申请：200，批准金额等于申请金额，审批记录标记负责人自审。
        HttpResponse<String> approval = post(decisionPath(applicationId), decisionBody("APPROVE"), ownerSession);
        assertThat(approval.statusCode()).as("负责人批准本人申请应成功返回 200").isEqualTo(200);
        JsonNode approved = dataOf(approval);
        assertThat(approved.path("approvedAmount").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(approved.path("application").path("status").asText()).isEqualTo("APPROVED");
        assertThat(approved.path("application").path("approvedAmount").decimalValue())
                .isEqualByComparingTo(REQUESTED_AMOUNT);

        JsonNode record = approved.path("approvalRecord");
        assertThat(record.path("action").asText()).isEqualTo("APPROVE");
        assertThat(record.path("approverAccountId").asLong()).isEqualTo(ownerId);
        assertThat(record.path("ownerSelfReview").asBoolean())
                .as("审批人等于申请人时应标记负责人自审").isTrue();
        assertThat(record.path("approvedAmount").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        String operationNumber = record.path("operationNumber").asText();
        assertThat(operationNumber).isNotBlank();

        // 数据库：申请人、经办人与审批人都是负责人本人，自审标记落库。
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(applicantAccountIdOf(applicationId)).isEqualTo(ownerId);
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(approverAccountIdOf(applicationId)).isEqualTo(ownerId);
        assertThat(ownerSelfReviewOf(applicationId))
                .as("approval_record.owner_self_review 应记录自审").isTrue();

        // 与普通成员申请同一套额度规则：两级占用各记一次，流水成对且共用操作编号。
        assertThat(teamOccupiedBudget(teamId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget(teamId, projectId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        List<Map<String, Object>> transactions = budgetTransactionsOf(applicationId);
        assertThat(transactions).hasSize(2);
        assertThat(transactions).extracting(row -> row.get("budget_object"))
                .containsExactlyInAnyOrder("TEAM", "PROJECT");
        for (Map<String, Object> transaction : transactions) {
            assertThat(transaction.get("operation_no")).isEqualTo(operationNumber);
            assertThat(transaction.get("change_type")).isEqualTo("OCCUPY");
            assertThat(transaction.get("team_id")).isEqualTo(teamId);
            assertThat(transaction.get("project_id")).isEqualTo(projectId);
            assertThat(new BigDecimal(transaction.get("amount_before").toString()))
                    .isEqualByComparingTo("0.00");
            assertThat(new BigDecimal(transaction.get("amount_after").toString()))
                    .isEqualByComparingTo(REQUESTED_AMOUNT);
        }

        // 复用预算查询入口核对占用：团队 10000.00 − 1894.00 = 8106.00，项目 5000.00 − 1894.00 = 3106.00。
        JsonNode teamBudget = dataOf(get("/api/v1/teams/" + teamId + "/budget", ownerSession));
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("8106.00");
        JsonNode projectBudget = dataOf(get("/api/v1/teams/" + teamId + "/projects/" + projectId + "/budget",
                ownerSession));
        assertThat(projectBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectBudget.path("remainingLimit").decimalValue()).isEqualByComparingTo("3106.00");

        // HTTP 回查详情：申请人、审批人与自审标记同源可见。
        JsonNode detail = detailData(applicationId, ownerSession);
        assertThat(detail.path("applicantAccountId").asLong()).isEqualTo(ownerId);
        assertThat(detail.path("applicantUsername").asText()).isEqualTo(OWNER_USERNAME);
        assertThat(detail.path("status").asText()).isEqualTo("APPROVED");
        assertThat(detail.path("approvalRecords")).hasSize(1);
        JsonNode detailRecord = detail.path("approvalRecords").get(0);
        assertThat(detailRecord.path("operationNumber").asText()).isEqualTo(operationNumber);
        assertThat(detailRecord.path("approverAccountId").asLong()).isEqualTo(ownerId);
        assertThat(detailRecord.path("ownerSelfReview").asBoolean()).isTrue();
    }

    @Test
    void ownerApprovingMemberApplicationIsNotMarkedSelfReview() throws Exception {
        // 普通成员提交，负责人审批：同一套额度规则，但审批人不是申请人，自审标记为假。
        HttpResponse<String> submission = post(submissionPath(teamId),
                submissionBody(projectId, offerId, REQUESTED_AMOUNT, RENTAL_DURATION_HOURS),
                login(MEMBER_USERNAME));
        assertThat(submission.statusCode()).isEqualTo(201);
        long applicationId = dataOf(submission).path("applicationId").asLong();

        HttpResponse<String> approval = post(decisionPath(applicationId), decisionBody("APPROVE"),
                login(OWNER_USERNAME));
        assertThat(approval.statusCode()).isEqualTo(200);
        JsonNode record = dataOf(approval).path("approvalRecord");
        assertThat(record.path("approverAccountId").asLong()).isEqualTo(ownerId);
        // 字段必须实际返回，避免 asBoolean() 在字段缺失时按 false 空过。
        assertThat(record.has("ownerSelfReview")).isTrue();
        assertThat(record.path("ownerSelfReview").asBoolean())
                .as("审批他人的申请不应标记自审").isFalse();

        assertThat(applicantAccountIdOf(applicationId)).isEqualTo(memberId);
        assertThat(approverAccountIdOf(applicationId)).isEqualTo(ownerId);
        assertThat(ownerSelfReviewOf(applicationId)).isFalse();
        assertThat(teamOccupiedBudget(teamId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget(teamId, projectId)).isEqualByComparingTo(REQUESTED_AMOUNT);

        JsonNode detail = detailData(applicationId, login(MEMBER_USERNAME));
        assertThat(detail.path("applicantAccountId").asLong()).isEqualTo(memberId);
        assertThat(detail.path("approvalRecords")).hasSize(1);
        assertThat(detail.path("approvalRecords").get(0).path("approverAccountId").asLong()).isEqualTo(ownerId);
        assertThat(detail.path("approvalRecords").get(0).path("ownerSelfReview").asBoolean()).isFalse();
    }

    @Test
    void selfApprovalIsBlockedByTeamBudgetShortfallWithoutOccupation() throws Exception {
        // 团队可用预算先于项目额度校验：团队 1000.00、项目 500.00，申请 1894.00。
        setLimits("1000.00", "500.00");
        String ownerSession = login(OWNER_USERNAME);
        long applicationId = submitOwnApplication(ownerSession);

        HttpResponse<String> approval = post(decisionPath(applicationId), decisionBody("APPROVE"), ownerSession);

        // 自审不绕过额度检查：与普通审批同样的错误码与拦截点。
        assertError(approval, 409, "INSUFFICIENT_BUDGET");
        assertThat(messageOf(approval)).contains("团队");
        String selfApprovalMessage = messageOf(approval);

        // 申请仍待审批，无审批记录、无流水、无新增占用。
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(approvedAmountOf(applicationId)).isNull();
        assertThat(countOf("approval_record")).isZero();
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget(teamId)).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget(teamId, projectId)).isEqualByComparingTo("0");
        JsonNode teamBudget = dataOf(get("/api/v1/teams/" + teamId + "/budget", ownerSession));
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("1000.00");
        JsonNode projectBudget = dataOf(get("/api/v1/teams/" + teamId + "/projects/" + projectId + "/budget",
                ownerSession));
        assertThat(projectBudget.path("remainingLimit").decimalValue()).isEqualByComparingTo("500.00");

        // 同一额度下普通成员的申请也被同一处拦截，且原因文案一致，证明自审与普通审批同源。
        HttpResponse<String> memberSubmission = post(submissionPath(teamId),
                submissionBody(projectId, offerId, REQUESTED_AMOUNT, RENTAL_DURATION_HOURS),
                login(MEMBER_USERNAME));
        assertThat(memberSubmission.statusCode()).isEqualTo(201);
        long memberApplicationId = dataOf(memberSubmission).path("applicationId").asLong();
        HttpResponse<String> memberApproval = post(decisionPath(memberApplicationId), decisionBody("APPROVE"),
                ownerSession);
        assertError(memberApproval, 409, "INSUFFICIENT_BUDGET");
        assertThat(messageOf(memberApproval)).isEqualTo(selfApprovalMessage);
        assertThat(statusOf(memberApplicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(countOf("approval_record")).isZero();
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget(teamId)).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget(teamId, projectId)).isEqualByComparingTo("0");
    }

    @Test
    void selfApprovalIsBlockedByProjectLimitShortfallWithoutOccupation() throws Exception {
        // 团队额度足够、项目剩余额度不足：只有项目上限拦截。
        setLimits("10000.00", "1000.00");
        String ownerSession = login(OWNER_USERNAME);
        long applicationId = submitOwnApplication(ownerSession);

        HttpResponse<String> approval = post(decisionPath(applicationId), decisionBody("APPROVE"), ownerSession);

        assertError(approval, 409, "INSUFFICIENT_BUDGET");
        assertThat(messageOf(approval)).contains("项目");
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(approvedAmountOf(applicationId)).isNull();
        assertThat(countOf("approval_record")).isZero();
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget(teamId)).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget(teamId, projectId)).isEqualByComparingTo("0");
        JsonNode teamBudget = dataOf(get("/api/v1/teams/" + teamId + "/budget", ownerSession));
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo("0");
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("10000.00");
        JsonNode projectBudget = dataOf(get("/api/v1/teams/" + teamId + "/projects/" + projectId + "/budget",
                ownerSession));
        assertThat(projectBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo("0");
        assertThat(projectBudget.path("remainingLimit").decimalValue()).isEqualByComparingTo("1000.00");
    }

    @Test
    void ownerSubmissionUsesSameQuoteValidation() throws Exception {
        // 当前报价校验发生在提交入口，负责人与普通成员共用同一校验：过期报价按 409
        // QUOTE_UPDATE_REQUIRED 拒绝。审批时的报价重核属 7-6，不在本票范围。
        long expiredOfferId = insertOfferWithQuote(LocalDateTime.now().minusDays(2),
                LocalDateTime.now().minusDays(1));

        HttpResponse<String> submission = post(submissionPath(teamId),
                submissionBody(projectId, expiredOfferId, REQUESTED_AMOUNT, RENTAL_DURATION_HOURS),
                login(OWNER_USERNAME));

        assertError(submission, 409, "QUOTE_UPDATE_REQUIRED");
        assertThat(countOf("compute_application")).isZero();
        assertThat(countOf("application_snapshot")).isZero();
    }

    // ---- 夹具 ----

    /** 负责人用本人账号经真实提交入口提交一笔本人申请，返回申请编号。 */
    private long submitOwnApplication(String ownerSession) throws Exception {
        HttpResponse<String> response = post(submissionPath(teamId),
                submissionBody(projectId, offerId, REQUESTED_AMOUNT, RENTAL_DURATION_HOURS), ownerSession);
        assertThat(response.statusCode()).as("负责人提交本人申请应成功返回 201").isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
    }

    /** 改写两级额度，用于制造额度不足；占用仍从零开始。 */
    private void setLimits(String teamTotalBudget, String projectLimit) {
        jdbcTemplate.update("UPDATE team_budget SET total_budget = ? WHERE team_id = ?",
                new BigDecimal(teamTotalBudget), teamId);
        jdbcTemplate.update("UPDATE project_budget SET project_limit = ? WHERE team_id = ? AND project_id = ?",
                new BigDecimal(projectLimit), teamId, projectId);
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

    /**
     * 写入一条按卡计费的完整报价（有固定费用与必收项），返回方案编号。
     * 核验时间与到期时间由调用方指定，用于区分有效报价与过期报价。
     */
    private long insertOfferWithQuote(LocalDateTime verifiedAt, LocalDateTime expiresAt) {
        int seq = ++offerSequence;
        String platformSource = "https://self-approval-platform.example/seq-" + seq;
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('自审平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/self-approval-a100-" + seq;
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://self-approval-platform.example/a100-8-" + seq;
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, 'https://self-approval-platform.example/a100-8/order',
                        'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId, offerSource);
        long offer = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class, offerSource);
        // 单价 9.50/卡时、固定 50.00、必收 20.00，按 8 卡 × 24 小时估算得 1894.00。
        jdbcTemplate.update("""
                INSERT INTO reference_quote
                    (offer_id, source_url, currency, billing_mode, unit_price, fixed_fee,
                     billing_quantity, mandatory_fee, verified_at, expires_at)
                VALUES (?, ?, 'CNY', 'PER_GPU_HOUR',
                        9.50, 50.00, 8.0000, 20.00, ?, ?)
                """, offer, offerSource + "/quote", Timestamp.valueOf(verifiedAt),
                Timestamp.valueOf(expiresAt));
        return offer;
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

    private long applicantAccountIdOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT applicant_account_id FROM compute_application WHERE id = ?", Long.class, applicationId);
    }

    private long approverAccountIdOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT approver_account_id FROM approval_record WHERE application_id = ?",
                Long.class, applicationId);
    }

    private boolean ownerSelfReviewOf(long applicationId) {
        Boolean value = jdbcTemplate.queryForObject(
                "SELECT owner_self_review FROM approval_record WHERE application_id = ?",
                Boolean.class, applicationId);
        return Boolean.TRUE.equals(value);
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

    private String decisionBody(String action) throws Exception {
        return objectMapper.writeValueAsString(Map.of("action", action));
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
