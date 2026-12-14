package com.computenexus.applications;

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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 08 票验收：负责人确认未租借后取消已批准申请，同时释放两级占用。
 *
 * <p>真实内嵌容器 + 真实 H2 + Flyway 迁移。身份全部来自真实登录；待审批申请由 02 票的真实提交
 * 入口准备，批准走 05 票的真实决策入口，已租借用例由 8-2 的真实费用登记入口准备，取消走 7-7
 * 扩展后的同一 POST 入口。成功释放逐项核对响应、两级占用、两条同操作编号流水与审批记录；
 * 已租借、重复取消与权限失败逐项核对零写入。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationApprovedCancellationTest {

    private static final String OWNER_A_USERNAME = "appr-cancel-owner-a";

    private static final String MEMBER_A1_USERNAME = "appr-cancel-member-a1";

    private static final String MEMBER_A2_USERNAME = "appr-cancel-member-a2";

    private static final String OWNER_B_USERNAME = "appr-cancel-owner-b";

    private static final String UNJOINED_USERNAME = "appr-cancel-unjoined";

    private static final String TEAM_A_NAME = "获批取消团队A";

    private static final String TEAM_B_NAME = "获批取消团队B";

    /** 批准金额：8 卡 × 9.50 × 24 小时 + 固定费用 50 + 必收项 20。 */
    private static final String APPROVED_AMOUNT = "1894.00";

    private static final String RENTAL_DURATION_HOURS = "24";

    private static final String CANCEL_REASON = "负责人已核实第三方平台未下单，取消本次申请";

    private static final String EXPENSE_ITEM_NAME = "算力费用";

    private static final String EXPENSE_ITEM_AMOUNT = "1600.75";

    private static final String EVIDENCE_URL = "https://billing.example/appr-cancel-08.png";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private AccountSessionFixture accounts;

    private Long ownerAId;

    private Long memberA1Id;

    private Long teamAId;

    private Long projectA1Id;

    private Long offerId;

    /** 夹具内已生成的方案数，用于来源链接唯一后缀。 */
    private int offerSequence;

    @BeforeEach
    void prepareAccountsTeamsBudgetsAndQuote() throws Exception {
        cleanTables();

        accounts = new AccountSessionFixture(port, objectMapper);
        ownerAId = accounts.register(OWNER_A_USERNAME);
        memberA1Id = accounts.register(MEMBER_A1_USERNAME);
        accounts.register(MEMBER_A2_USERNAME);
        Long ownerBId = accounts.register(OWNER_B_USERNAME);
        accounts.register(UNJOINED_USERNAME);

        teamAId = newTeam(TEAM_A_NAME, ownerAId);
        Long teamBId = newTeam(TEAM_B_NAME, ownerBId);
        projectA1Id = newProject("获批取消项目A1", teamAId);

        insertMembership(teamAId, memberA1Id);
        insertMembership(teamAId, accountId(MEMBER_A2_USERNAME));
        insertMembership(teamBId, ownerBId);

        // 两级额度都足以批准 1894.00，取消后应回到初始余额。
        jdbcTemplate.update("INSERT INTO team_budget (team_id, currency, total_budget) VALUES (?, 'CNY', 10000.00)",
                teamAId);
        jdbcTemplate.update("INSERT INTO project_budget (team_id, project_id, project_limit) VALUES (?, ?, 5000.00)",
                teamAId, projectA1Id);

        offerId = insertOfferWithQuote();
    }

    @AfterEach
    void cleanTables() {
        // 流水引用费用登记，先删流水再删费用登记（结算流水带费用登记关联）。
        jdbcTemplate.update("DELETE FROM budget_transaction");
        jdbcTemplate.update("DELETE FROM expense_item");
        jdbcTemplate.update("DELETE FROM expense_evidence");
        jdbcTemplate.update("DELETE FROM expense");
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
    void ownerCancelsApprovedApplicationAndReleasesBothBudgets() throws Exception {
        long applicationId = approvedApplication();

        HttpResponse<String> cancelled = post(cancellationPath(applicationId),
                cancellationBody(CANCEL_REASON, true), accounts.login(OWNER_A_USERNAME));
        assertThat(cancelled.statusCode()).as("负责人确认未租借后取消已批准申请应返回 200，实得 %s",
                cancelled.body()).isEqualTo(200);
        JsonNode data = dataOf(cancelled);

        // 响应：申请已取消，释放金额等于批准金额，取消记录由负责人办理。
        JsonNode application = data.path("application");
        assertThat(application.path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(application.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(application.path("approvedAmount").decimalValue()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(data.path("releasedAmount").decimalValue()).isEqualByComparingTo(APPROVED_AMOUNT);
        JsonNode record = data.path("cancellationRecord");
        assertThat(record.path("action").asText()).isEqualTo("CANCEL");
        assertThat(record.path("reason").asText()).isEqualTo(CANCEL_REASON);
        assertThat(record.path("approverAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(record.path("ownerSelfReview").asBoolean()).as("取消不是负责人自审").isFalse();
        assertThat(record.path("approvedAmount").isMissingNode()).isTrue();
        assertThat(record.path("operationNumber").asText()).isNotBlank();

        // 数据库：状态已取消，批准金额保留作历史；两级占用同步归零。
        assertThat(applicationStatus(applicationId)).isEqualTo("CANCELLED");
        assertThat(applicationApprovedAmount(applicationId)).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");

        // 流水：批准 2 条占用 + 取消 2 条释放；释放两条共用新操作编号，对象分别为团队与项目。
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(4);
        List<Map<String, Object>> releases = budgetTransactionsOfType(applicationId, "RELEASE");
        assertThat(releases).hasSize(2);
        assertThat(releases.get(0).get("operation_no")).isEqualTo(releases.get(1).get("operation_no"));
        assertThat(releases.get(0).get("operation_no")).isNotEqualTo(occupationOperationNumber(applicationId));
        assertThat(releases).extracting(row -> row.get("budget_object"))
                .containsExactlyInAnyOrder("TEAM", "PROJECT");
        for (Map<String, Object> release : releases) {
            assertThat((BigDecimal) release.get("amount_before")).isEqualByComparingTo(APPROVED_AMOUNT);
            assertThat((BigDecimal) release.get("amount_after")).isEqualByComparingTo("0.00");
            assertThat(release.get("recorded_at")).isNotNull();
        }

        // 预算查询：释放后可用预算与项目剩余额度回到初始值。
        JsonNode teamBudget = dataOf(get("/api/v1/teams/" + teamAId + "/budget",
                accounts.login(OWNER_A_USERNAME)));
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("10000.00");
        JsonNode projectBudget = dataOf(get("/api/v1/teams/" + teamAId + "/projects/" + projectA1Id + "/budget",
                accounts.login(OWNER_A_USERNAME)));
        assertThat(projectBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(projectBudget.path("remainingLimit").decimalValue()).isEqualByComparingTo("5000.00");

        // 审批历史：批准与取消各一条，取消原因可回查。
        assertThat(approvalRecordCount(applicationId)).isEqualTo(2);
        assertThat(approvalRecordColumnOfAction(applicationId, "CANCEL", "reason")).isEqualTo(CANCEL_REASON);
        assertThat(approvalRecordColumnOfAction(applicationId, "CANCEL", "approver_account_id"))
                .isEqualTo(String.valueOf(ownerAId));
        JsonNode detail = dataOf(get("/api/v1/applications/" + applicationId, accounts.login(OWNER_A_USERNAME)));
        assertThat(detail.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(detail.path("approvalRecords")).hasSize(2);
        assertThat(detail.path("approvalRecords").get(0).path("action").asText()).isEqualTo("APPROVE");
        assertThat(detail.path("approvalRecords").get(1).path("action").asText()).isEqualTo("CANCEL");
    }

    @Test
    void rentalRecordedThroughExpenseSubmissionBlocksCancellationAndKeepsEverything() throws Exception {
        long applicationId = approvedApplication();
        registerExpense(applicationId);
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);

        // 请求仍声明未租借，但库内已有费用登记：业务记录优先，返回 RENTAL_ALREADY_OCCURRED。
        HttpResponse<String> refused = post(cancellationPath(applicationId),
                cancellationBody(CANCEL_REASON, true), accounts.login(OWNER_A_USERNAME));
        assertError(refused, 409, "RENTAL_ALREADY_OCCURRED");

        // 申请状态、两级占用、流水、审批记录与费用登记全部保持原值。
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(2);
        assertThat(budgetTransactionsOfType(applicationId, "RELEASE")).isEmpty();
        assertThat(approvalRecordCount(applicationId)).isEqualTo(1);
        assertThat(expenseCount()).isEqualTo(1);
    }

    @Test
    void settledApplicationIsTreatedAsRentalOccurredWithoutRelease() throws Exception {
        long applicationId = approvedApplication();
        // 结算为已过已批准的状态：即使本轮没有费用登记行，也说明租借已发生。
        jdbcTemplate.update("UPDATE compute_application SET status = 'SETTLED' WHERE id = ?", applicationId);

        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON, true),
                accounts.login(OWNER_A_USERNAME)), 409, "RENTAL_ALREADY_OCCURRED");
        assertThat(applicationStatus(applicationId)).isEqualTo("SETTLED");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(2);
        assertThat(budgetTransactionsOfType(applicationId, "RELEASE")).isEmpty();
    }

    @Test
    void repeatedCancellationDoesNotReleaseTwice() throws Exception {
        long applicationId = approvedApplication();
        assertThat(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON, true),
                accounts.login(OWNER_A_USERNAME)).statusCode()).isEqualTo(200);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(4);

        // 再次取消：状态已取消，409 拒绝，不追加记录或释放流水。
        assertError(post(cancellationPath(applicationId), cancellationBody("再次取消", true),
                accounts.login(OWNER_A_USERNAME)), 409, "INVALID_TRANSITION");
        assertThat(applicationStatus(applicationId)).isEqualTo("CANCELLED");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(4);
        assertThat(budgetTransactionsOfType(applicationId, "RELEASE")).hasSize(2);
        assertThat(approvalRecordCount(applicationId)).isEqualTo(2);
        assertThat(approvalRecordColumnOfAction(applicationId, "CANCEL", "reason")).isEqualTo(CANCEL_REASON);
    }

    @Test
    void approvedCancellationRequiresOwnerAndConfirmationWithoutChangingAnything() throws Exception {
        long applicationId = approvedApplication();

        // 未登录 401。
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON, true), null),
                401, "AUTH_REQUIRED");
        // 已批准取消必须由所属团队负责人办理：原申请人按既有未批准口径之外的状态冲突 409 拒绝。
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON, true),
                accounts.login(MEMBER_A1_USERNAME)), 409, "INVALID_TRANSITION");
        // 同队其他成员、其他团队负责人与无团队身份账号：按不可见 404。
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON, true),
                accounts.login(MEMBER_A2_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON, true),
                accounts.login(OWNER_B_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON, true),
                accounts.login(UNJOINED_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        // 已批准必须明确确认未租借：缺失或为否都按输入不合法 422 拒绝。
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON, null),
                accounts.login(OWNER_A_USERNAME)), 422, "INVALID_INPUT");
        assertError(post(cancellationPath(applicationId), cancellationBody(CANCEL_REASON, false),
                accounts.login(OWNER_A_USERNAME)), 422, "INVALID_INPUT");
        // 原因仍为必填。
        assertError(post(cancellationPath(applicationId), cancellationBody(null, true),
                accounts.login(OWNER_A_USERNAME)), 422, "INVALID_INPUT");

        // 全部失败后：仍已批准，两级占用、流水与审批记录保持批准后的原值。
        assertThat(applicationStatus(applicationId)).isEqualTo("APPROVED");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(2);
        assertThat(budgetTransactionsOfType(applicationId, "RELEASE")).isEmpty();
        assertThat(approvalRecordCount(applicationId)).isEqualTo(1);
    }

    // ---- 夹具 ----

    /** 提交并批准一笔申请，返回已批准的申请编号（两级占用均为 1894.00）。 */
    private long approvedApplication() throws Exception {
        long applicationId = submitPendingApplication();
        HttpResponse<String> approval = post(decisionPath(applicationId), decisionBody("APPROVE"),
                accounts.login(OWNER_A_USERNAME));
        assertThat(approval.statusCode()).as("夹具批准应成功返回 200，实得 %s", approval.body()).isEqualTo(200);
        assertThat(applicationStatus(applicationId)).isEqualTo("APPROVED");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        return applicationId;
    }

    private long submitPendingApplication() throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("projectId", String.valueOf(projectA1Id));
        body.put("offerId", String.valueOf(offerId));
        body.put("requestedAmount", APPROVED_AMOUNT);
        body.put("rentalDurationHours", RENTAL_DURATION_HOURS);
        HttpResponse<String> response = post("/api/v1/teams/" + teamAId + "/applications",
                objectMapper.writeValueAsString(body), accounts.login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("夹具提交应成功返回 201，实得 %s", response.body()).isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
    }

    /** 用 8-2 的真实费用登记入口准备「已发生租借」：登记一项费用与一张凭证。 */
    private void registerExpense(long applicationId) throws Exception {
        Map<String, Object> item = new HashMap<>();
        item.put("name", EXPENSE_ITEM_NAME);
        item.put("amount", EXPENSE_ITEM_AMOUNT);
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(item);
        List<Map<String, String>> evidences = new ArrayList<>();
        evidences.add(Map.of("evidenceUrl", EVIDENCE_URL));
        Map<String, Object> body = new HashMap<>();
        body.put("items", items);
        body.put("evidences", evidences);
        HttpResponse<String> response = post("/api/v1/applications/" + applicationId + "/expense",
                objectMapper.writeValueAsString(body), accounts.login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("费用登记夹具应成功返回 201，实得 %s", response.body())
                .isEqualTo(201);
    }

    private long newTeam(String name, Long ownerAccountId) {
        jdbcTemplate.update("INSERT INTO team (name, owner_account_id) VALUES (?, ?)", name, ownerAccountId);
        return jdbcTemplate.queryForObject("SELECT id FROM team WHERE name = ?", Long.class, name);
    }

    private long newProject(String name, long teamId) {
        jdbcTemplate.update("INSERT INTO project (name, team_id) VALUES (?, ?)", name, teamId);
        return jdbcTemplate.queryForObject("SELECT id FROM project WHERE name = ?", Long.class, name);
    }

    private void insertMembership(long teamId, long accountId) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, 'ACTIVE')",
                teamId, accountId);
    }

    /** 写入一条按卡计费的完整报价（有固定费用与必收项），返回方案编号。 */
    private long insertOfferWithQuote() {
        int seq = ++offerSequence;
        String platformSource = "https://appr-cancel-platform.example/seq-" + seq;
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('获批取消平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/appr-cancel-a100-" + seq;
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://appr-cancel-platform.example/a100-8-" + seq;
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, 'https://appr-cancel-platform.example/a100-8/order',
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
                VALUES (?, ?, 'CNY', 'PER_GPU_HOUR', 9.50, 50.00, 8.0000, 20.00, ?, ?)
                """, offer, offerSource + "/quote", Timestamp.valueOf(verifiedAt), Timestamp.valueOf(expiresAt));
        return offer;
    }

    // ---- 数据库断言 ----

    private String applicationStatus(long applicationId) {
        return jdbcTemplate.queryForObject("SELECT status FROM compute_application WHERE id = ?",
                String.class, applicationId);
    }

    private BigDecimal applicationApprovedAmount(long applicationId) {
        return jdbcTemplate.queryForObject("SELECT approved_amount FROM compute_application WHERE id = ?",
                BigDecimal.class, applicationId);
    }

    private BigDecimal teamOccupiedBudget() {
        return jdbcTemplate.queryForObject("SELECT occupied_budget FROM team_budget WHERE team_id = ?",
                BigDecimal.class, teamAId);
    }

    private BigDecimal projectOccupiedBudget() {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM project_budget WHERE team_id = ? AND project_id = ?",
                BigDecimal.class, teamAId, projectA1Id);
    }

    private long budgetTransactionCount(long applicationId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM budget_transaction WHERE compute_application_id = ?", Long.class, applicationId);
        return count == null ? 0L : count;
    }

    private List<Map<String, Object>> budgetTransactionsOfType(long applicationId, String changeType) {
        return jdbcTemplate.queryForList("""
                SELECT operation_no, team_id, project_id, compute_application_id, budget_object,
                       change_type, amount_before, amount_after, recorded_at
                FROM budget_transaction
                WHERE compute_application_id = ? AND change_type = ?
                ORDER BY budget_object DESC
                """, applicationId, changeType);
    }

    private String occupationOperationNumber(long applicationId) {
        return jdbcTemplate.queryForObject("""
                SELECT operation_no FROM budget_transaction
                WHERE compute_application_id = ? AND change_type = 'OCCUPY'
                LIMIT 1
                """, String.class, applicationId);
    }

    private long approvalRecordCount(long applicationId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM approval_record WHERE application_id = ?", Long.class, applicationId);
        return count == null ? 0L : count;
    }

    private String approvalRecordColumnOfAction(long applicationId, String action, String column) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM approval_record WHERE application_id = ? AND action = ?",
                String.class, applicationId, action);
    }

    private long expenseCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM expense", Long.class);
        return count == null ? 0L : count;
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    // ---- HTTP ----

    private String cancellationPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/cancellation";
    }

    private String decisionPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/decisions";
    }

    private String cancellationBody(String reason, Boolean confirmedNoRental) throws Exception {
        Map<String, Object> body = new HashMap<>();
        if (reason != null) {
            body.put("reason", reason);
        }
        if (confirmedNoRental != null) {
            body.put("confirmedNoRental", confirmedNoRental);
        }
        return objectMapper.writeValueAsString(body);
    }

    private String decisionBody(String action) throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("action", action);
        return objectMapper.writeValueAsString(body);
    }

    private HttpResponse<String> post(String path, String jsonBody, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(accounts.url(path)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(accounts.url(path))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode dataOf(HttpResponse<String> response) throws Exception {
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).as("期望成功返回，实得 %s", response.body()).isEqualTo("0");
        return body.path("data");
    }

    private void assertError(HttpResponse<String> response, int expectedStatus, String expectedCode)
            throws Exception {
        assertThat(response.statusCode()).as("期望 %s，实得 %s", expectedStatus, response.body())
                .isEqualTo(expectedStatus);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(expectedCode);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }
}
