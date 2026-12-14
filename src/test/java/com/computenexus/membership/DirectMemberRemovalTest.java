package com.computenexus.membership;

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
 * 团队成员 03 票验收：负责人直接移除成员，并在同一事务内处理该成员的在途算力申请。
 *
 * <p>验收接缝是 HTTP：移除走 {@code POST /api/v1/teams/{teamId}/members/{membershipId}/removal}，
 * 回查走规格第 4 节的 {@code GET /api/v1/teams/{teamId}/members}。身份全部来自真实登录会话，
 * 数据来自真实 H2 + Flyway 迁移。在途申请由既有真实入口准备：02 票提交、03 票退回、05 票批准、
 * 8-2 费用登记；已结算历史没有对外的结算入口（8-4 票未进入基线），按既有测试口径直改状态模拟。
 *
 * <p>断言覆盖：成员关系转为已移除、原成员失去团队权限；待审批与待修改申请按 7-7 规则取消并留记录；
 * 已批准与待费用确认申请改经办人为负责人且保留原申请人；已结算历史、两级占用、费用与快照保持原值。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DirectMemberRemovalTest {

    private static final String OWNER_A_USERNAME = "remove-owner-a";

    private static final String MEMBER_USERNAME = "remove-member";

    private static final String OTHER_MEMBER_USERNAME = "remove-other-member";

    private static final String OWNER_B_USERNAME = "remove-owner-b";

    private static final String UNJOINED_USERNAME = "remove-unjoined";

    private static final String ADMIN_USERNAME = "remove-platform-admin";

    private static final String TEAM_A_NAME = "移除团队A";

    private static final String TEAM_B_NAME = "移除团队B";

    private static final String PROJECT_A_NAME = "移除项目A";

    /** 一笔完整报价的批准金额：8 卡 × 9.50 × 24 小时 + 固定费用 50 + 必收项 20。 */
    private static final String APPROVED_AMOUNT = "1894.00";

    private static final String RENTAL_DURATION_HOURS = "24";

    private static final String EXPENSE_ITEM_AMOUNT = "1600.75";

    private static final String EVIDENCE_URL = "https://billing.example/remove-member.png";

    private static final String MEMBERS_PATH = "/api/v1/teams/%d/members";

    private static final String REMOVAL_PATH = "/api/v1/teams/%d/members/%d/removal";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private AccountSessionFixture accounts;

    private Long ownerAId;

    private Long ownerBId;

    private Long memberId;

    private Long otherMemberId;

    private Long teamAId;

    private Long teamBId;

    private Long projectAId;

    private Long offerId;

    /** 成员在团队 A 的成员关系编号。 */
    private Long membershipId;

    @BeforeEach
    void prepareAccountsTeamsBudgetsAndQuote() throws Exception {
        cleanTables();

        accounts = new AccountSessionFixture(port, objectMapper);
        ownerAId = accounts.register(OWNER_A_USERNAME);
        ownerBId = accounts.register(OWNER_B_USERNAME);
        memberId = accounts.register(MEMBER_USERNAME);
        otherMemberId = accounts.register(OTHER_MEMBER_USERNAME);
        accounts.register(UNJOINED_USERNAME);
        markAdmin(accounts.register(ADMIN_USERNAME));

        teamAId = newTeam(TEAM_A_NAME, ownerAId);
        teamBId = newTeam(TEAM_B_NAME, ownerBId);
        projectAId = newProject(PROJECT_A_NAME, teamAId);

        membershipId = insertMembership(teamAId, memberId);
        insertMembership(teamAId, otherMemberId);
        insertMembership(teamBId, otherMemberId);

        // 三笔已批准系列申请共占用 5682.00（1894.00 × 3），两级额度都留有余量。
        jdbcTemplate.update("INSERT INTO team_budget (team_id, currency, total_budget) VALUES (?, 'CNY', 20000.00)",
                teamAId);
        jdbcTemplate.update("INSERT INTO project_budget (team_id, project_id, project_limit) VALUES (?, ?, 8000.00)",
                teamAId, projectAId);

        offerId = insertOfferWithQuote();
    }

    @AfterEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM expense_item");
        jdbcTemplate.update("DELETE FROM expense_evidence");
        jdbcTemplate.update("DELETE FROM expense");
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
    void ownerRemovesMemberAndSettlesInFlightApplicationsInOneOperation() throws Exception {
        long pendingApprovalId = submitApplication();
        long pendingRevisionId = submitApplication();
        assertThat(returnApplication(pendingRevisionId)).isEqualTo(200);
        long approvedId = submitApplication();
        assertThat(approveApplication(approvedId)).isEqualTo(200);
        long pendingExpenseId = submitApplication();
        assertThat(approveApplication(pendingExpenseId)).isEqualTo(200);
        assertThat(registerExpense(pendingExpenseId)).isEqualTo(201);
        long settledId = submitApplication();
        assertThat(approveApplication(settledId)).isEqualTo(200);
        // 已结算历史：8-4 结算入口不在基线，按既有测试口径以库内状态模拟。
        jdbcTemplate.update("UPDATE compute_application SET status = 'SETTLED' WHERE id = ?", settledId);

        assertThat(applicationStatus(pendingExpenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("5682.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("5682.00");

        List<Map<String, Object>> snapshotsBefore = allRows(
                "SELECT application_id, revision, offer_id, requested_amount, currency, rental_duration_hours "
                        + "FROM application_snapshot ORDER BY application_id, revision");
        List<Map<String, Object>> transactionsBefore = allRows(
                "SELECT * FROM budget_transaction ORDER BY id");
        Map<String, Object> expenseBefore = singleRow("SELECT * FROM expense");
        Timestamp membershipCreatedAtBefore = membershipCreatedAt();

        HttpResponse<String> removed = post(REMOVAL_PATH.formatted(teamAId, membershipId), null,
                accounts.login(OWNER_A_USERNAME));
        assertThat(removed.statusCode()).as("负责人移除成员应返回 200，实得 %s", removed.body()).isEqualTo(200);
        JsonNode data = dataOf(removed);
        assertThat(data.path("id").asLong()).isEqualTo(membershipId);
        assertThat(data.path("teamId").asLong()).isEqualTo(teamAId);
        assertThat(data.path("accountId").asLong()).isEqualTo(memberId);
        assertThat(data.path("username").asText()).isEqualTo(MEMBER_USERNAME);
        assertThat(data.path("status").asText()).isEqualTo("REMOVED");

        // 成员关系：一次查询即为已移除，且关系本身的既有字段未被改写。
        assertThat(membershipStatus(membershipId)).isEqualTo("REMOVED");
        assertThat(membershipCreatedAt()).isEqualTo(membershipCreatedAtBefore);

        // 成员列表可回查：负责人通过规格第 4 节入口看到同一关系的已移除状态。
        JsonNode members = dataOf(get(MEMBERS_PATH.formatted(teamAId), accounts.login(OWNER_A_USERNAME)));
        assertThat(members.path("items")).hasSize(2);
        JsonNode memberRow = findMemberRow(members, membershipId);
        assertThat(memberRow.path("status").asText()).isEqualTo("REMOVED");
        assertThat(memberRow.path("username").asText()).isEqualTo(MEMBER_USERNAME);

        // 在途申请：待审批与待修改按 7-7 的未批准取消规则终止，保留记录。
        assertThat(applicationStatus(pendingApprovalId)).isEqualTo("CANCELLED");
        assertThat(applicationStatus(pendingRevisionId)).isEqualTo("CANCELLED");
        assertThat(approvalRecordCount(pendingApprovalId)).isEqualTo(1);
        assertThat(approvalRecordCount(pendingRevisionId)).isEqualTo(2);
        assertThat(approvalColumnOf(pendingApprovalId, "CANCEL", "approver_account_id")).isEqualTo(ownerAId);
        assertThat(approvalColumnOf(pendingRevisionId, "CANCEL", "approver_account_id")).isEqualTo(ownerAId);
        assertThat(String.valueOf(approvalColumnOf(pendingApprovalId, "CANCEL", "owner_self_review")))
                .isEqualTo("false");
        assertThat(String.valueOf(approvalColumnOf(pendingApprovalId, "CANCEL", "approved_amount")))
                .isEqualTo("null");
        assertThat(String.valueOf(approvalColumnOf(pendingApprovalId, "CANCEL", "reason")))
                .contains("移除");
        // 退回记录仍在：待修改转已取消没有覆盖此前的审批历史。
        assertThat(approvalColumnOf(pendingRevisionId, "RETURN", "reason")).isEqualTo("材料不全，请补充方案");

        // 已批准与待费用确认：经办人改为所属团队负责人，原申请人保留，状态与批准金额不变。
        assertThat(applicationStatus(approvedId)).isEqualTo("APPROVED");
        assertThat(applicationStatus(pendingExpenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        for (long applicationId : List.of(approvedId, pendingExpenseId)) {
            assertThat(applicantOf(applicationId)).isEqualTo(memberId);
            assertThat(handlerOf(applicationId)).isEqualTo(ownerAId);
            assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(APPROVED_AMOUNT);
        }
        // 已结算历史保留：状态、经办人与原申请人均不变。
        assertThat(applicationStatus(settledId)).isEqualTo("SETTLED");
        assertThat(applicantOf(settledId)).isEqualTo(memberId);
        assertThat(handlerOf(settledId)).isEqualTo(memberId);

        // 两级占用、预算流水、快照与费用保持原值：离队处理不释放、不改写历史。
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("5682.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("5682.00");
        assertThat(allRows("SELECT * FROM budget_transaction ORDER BY id")).isEqualTo(transactionsBefore);
        assertThat(allRows("SELECT application_id, revision, offer_id, requested_amount, currency, "
                + "rental_duration_hours FROM application_snapshot ORDER BY application_id, revision"))
                .isEqualTo(snapshotsBefore);
        assertThat(singleRow("SELECT * FROM expense")).isEqualTo(expenseBefore);

        // 预算接口同样可核对两级占用未释放：团队余额与项目剩余额度都扣着原占用。
        String ownerSession = accounts.login(OWNER_A_USERNAME);
        JsonNode teamBudget = dataOf(get("/api/v1/teams/" + teamAId + "/budget", ownerSession));
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo("5682.00");
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("14318.00");
        JsonNode projectBudget = dataOf(get("/api/v1/teams/" + teamAId + "/projects/" + projectAId + "/budget",
                ownerSession));
        assertThat(projectBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo("5682.00");
        assertThat(projectBudget.path("remainingLimit").decimalValue()).isEqualByComparingTo("2318.00");

        // 详情回查：负责人接手后可读，原申请人仍在历史里。
        JsonNode detail = dataOf(get("/api/v1/applications/" + approvedId, accounts.login(OWNER_A_USERNAME)));
        assertThat(detail.path("status").asText()).isEqualTo("APPROVED");
        assertThat(detail.path("applicantAccountId").asLong()).isEqualTo(memberId);
        assertThat(detail.path("handlerAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(detail.path("approvedAmount").decimalValue()).isEqualByComparingTo(APPROVED_AMOUNT);
        JsonNode cancelledDetail = dataOf(get("/api/v1/applications/" + pendingRevisionId,
                accounts.login(OWNER_A_USERNAME)));
        assertThat(cancelledDetail.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelledDetail.path("approvalRecords")).hasSize(2);

        // 原成员失去团队权限：预算与成员关系按不可见 404，本人申请不再可见。
        assertError(get("/api/v1/teams/" + teamAId + "/budget", accounts.login(MEMBER_USERNAME)),
                404, "TEAM_NOT_FOUND");
        assertError(get("/api/v1/applications/" + pendingApprovalId, accounts.login(MEMBER_USERNAME)),
                404, "APPLICATION_NOT_FOUND");
        assertError(get(MEMBERS_PATH.formatted(teamAId), accounts.login(MEMBER_USERNAME)), 404, "TEAM_NOT_FOUND");
    }

    @Test
    void removalIsOwnerOnlyAndScopedToTeamWithoutPartialWrite() throws Exception {
        long pendingApplicationId = submitApplication();
        long otherTeamMembershipId = membershipIdOf(teamBId, otherMemberId);

        // 未登录 401；本团队普通成员、同队其他成员、其他团队负责人、仅有平台管理员标记的账号 403。
        assertError(post(REMOVAL_PATH.formatted(teamAId, membershipId), null, null), 401, "401");
        assertError(post(REMOVAL_PATH.formatted(teamAId, membershipId), null,
                accounts.login(MEMBER_USERNAME)), 403, "403");
        assertError(post(REMOVAL_PATH.formatted(teamAId, membershipId), null,
                accounts.login(OTHER_MEMBER_USERNAME)), 403, "403");
        assertError(post(REMOVAL_PATH.formatted(teamAId, membershipId), null,
                accounts.login(OWNER_B_USERNAME)), 403, "403");
        assertError(post(REMOVAL_PATH.formatted(teamAId, membershipId), null,
                accounts.login(ADMIN_USERNAME)), 403, "403");

        // 其他团队的成员关系、不存在的编号与非法编号一律按不可见 404，不泄露关系存在性。
        assertError(post(REMOVAL_PATH.formatted(teamAId, otherTeamMembershipId), null,
                accounts.login(OWNER_A_USERNAME)), 404, "MEMBERSHIP_NOT_FOUND");
        assertError(post(REMOVAL_PATH.formatted(teamAId, 999999), null, accounts.login(OWNER_A_USERNAME)),
                404, "MEMBERSHIP_NOT_FOUND");
        assertError(post("/api/v1/teams/" + teamAId + "/members/abc/removal", null,
                accounts.login(OWNER_A_USERNAME)), 404, "MEMBERSHIP_NOT_FOUND");
        // 团队编号非法：与成员列表同口径返回 400，不用容器默认错误页。
        assertError(post("/api/v1/teams/abc/members/" + membershipId + "/removal", null,
                accounts.login(OWNER_A_USERNAME)), 400, "INVALID_INPUT");

        // 全部失败后：关系仍有效，申请与审批记录保持原状，无预算写入。
        assertThat(membershipStatus(membershipId)).isEqualTo("ACTIVE");
        assertThat(membershipStatus(otherTeamMembershipId)).isEqualTo("ACTIVE");
        assertThat(applicationStatus(pendingApplicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(handlerOf(pendingApplicationId)).isEqualTo(memberId);
        assertThat(approvalRecordCount(pendingApplicationId)).isZero();
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");
    }

    @Test
    void inactiveRemovedOrOwnerMembershipIsRefusedWithoutTouchingApplications() throws Exception {
        long pendingApplicationId = submitApplication();

        // 已失效关系不能再移除：与 02 票「失效关系只经新邀请恢复」一致。
        for (String inactiveStatus : List.of("LEFT", "REMOVED", "ACCOUNT_DISABLED")) {
            jdbcTemplate.update("UPDATE team_membership SET status = ? WHERE id = ?", inactiveStatus, membershipId);
            assertError(post(REMOVAL_PATH.formatted(teamAId, membershipId), null,
                    accounts.login(OWNER_A_USERNAME)), 409, "INVALID_TRANSITION");
            assertThat(membershipStatus(membershipId)).isEqualTo(inactiveStatus);
        }

        // 负责人本人的有效成员关系：负责人不是普通成员，不能经本入口移除本人。
        jdbcTemplate.update("UPDATE team_membership SET status = 'ACTIVE' WHERE id = ?", membershipId);
        long ownerMembershipId = insertMembership(teamAId, ownerAId);
        assertError(post(REMOVAL_PATH.formatted(teamAId, ownerMembershipId), null,
                accounts.login(OWNER_A_USERNAME)), 409, "INVALID_TRANSITION");
        assertThat(membershipStatus(ownerMembershipId)).isEqualTo("ACTIVE");

        // 重复移除：首次 200，再次 409，不产生第二条关系或额外记录。
        assertThat(post(REMOVAL_PATH.formatted(teamAId, membershipId), null,
                accounts.login(OWNER_A_USERNAME)).statusCode()).isEqualTo(200);
        assertError(post(REMOVAL_PATH.formatted(teamAId, membershipId), null,
                accounts.login(OWNER_A_USERNAME)), 409, "INVALID_TRANSITION");

        assertThat(membershipStatus(membershipId)).isEqualTo("REMOVED");
        assertThat(applicationStatus(pendingApplicationId)).isEqualTo("CANCELLED");
        assertThat(approvalRecordCount(pendingApplicationId)).isEqualTo(1);
    }

    @Test
    void memberListIsOwnerOnlyPagedAndValidated() throws Exception {
        String ownerSession = accounts.login(OWNER_A_USERNAME);

        HttpResponse<String> firstPage = get(MEMBERS_PATH.formatted(teamAId) + "?page=1&pageSize=1", ownerSession);
        assertThat(firstPage.statusCode()).isEqualTo(200);
        JsonNode page1 = dataOf(firstPage);
        assertThat(page1.path("items")).hasSize(1);
        assertThat(page1.path("items").get(0).path("accountId").asLong()).isEqualTo(memberId);
        assertThat(page1.path("items").get(0).path("status").asText()).isEqualTo("ACTIVE");
        assertThat(page1.path("page").asInt()).isEqualTo(1);
        assertThat(page1.path("pageSize").asInt()).isEqualTo(1);
        assertThat(page1.path("totalItems").asLong()).isEqualTo(2);
        assertThat(page1.path("totalPages").asInt()).isEqualTo(2);

        JsonNode page2 = dataOf(get(MEMBERS_PATH.formatted(teamAId) + "?page=2&pageSize=1", ownerSession));
        assertThat(page2.path("items")).hasSize(1);
        assertThat(page2.path("items").get(0).path("accountId").asLong()).isEqualTo(otherMemberId);

        // 默认分页：不传参数时页码 1、每页 20。
        JsonNode defaultPage = dataOf(get(MEMBERS_PATH.formatted(teamAId), ownerSession));
        assertThat(defaultPage.path("page").asInt()).isEqualTo(1);
        assertThat(defaultPage.path("pageSize").asInt()).isEqualTo(20);

        assertError(get(MEMBERS_PATH.formatted(teamAId), null), 401, "401");
        // 在团队范围内但不是负责人：可见但无权，403。
        assertError(get(MEMBERS_PATH.formatted(teamAId), accounts.login(MEMBER_USERNAME)), 403, "403");
        assertError(get(MEMBERS_PATH.formatted(teamAId), accounts.login(OTHER_MEMBER_USERNAME)), 403, "403");
        // 不在团队范围内（其他团队负责人、无团队身份账号）：按不可见 404，与预算读取同口径。
        assertError(get(MEMBERS_PATH.formatted(teamAId), accounts.login(OWNER_B_USERNAME)), 404, "TEAM_NOT_FOUND");
        assertError(get(MEMBERS_PATH.formatted(teamAId), accounts.login(UNJOINED_USERNAME)), 404, "TEAM_NOT_FOUND");
        assertError(get(MEMBERS_PATH.formatted(999999), ownerSession), 404, "TEAM_NOT_FOUND");
        assertError(get(MEMBERS_PATH.formatted(teamAId) + "?page=0", ownerSession), 400, "INVALID_INPUT");
        assertError(get(MEMBERS_PATH.formatted(teamAId) + "?pageSize=101", ownerSession), 400, "INVALID_INPUT");
        assertError(get("/api/v1/teams/abc/members", ownerSession), 400, "INVALID_INPUT");
    }

    @Test
    void applicantCancellationEntryKeepsItsPermissionBoundary() throws Exception {
        long applicationId = submitApplication();

        // 负责人不能代成员取消未批准申请：既有 7-7 入口的权限边界不随本票放宽。
        Map<String, String> body = new HashMap<>();
        body.put("reason", "负责人试图代成员取消");
        assertError(post("/api/v1/applications/" + applicationId + "/cancellation",
                objectMapper.writeValueAsString(body), accounts.login(OWNER_A_USERNAME)), 403, "FORBIDDEN");
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_APPROVAL");

        // 成员本人仍然可以取消自己的待审批申请。
        HttpResponse<String> cancelled = post("/api/v1/applications/" + applicationId + "/cancellation",
                objectMapper.writeValueAsString(body), accounts.login(MEMBER_USERNAME));
        assertThat(cancelled.statusCode()).isEqualTo(200);
        assertThat(dataOf(cancelled).path("application").path("status").asText()).isEqualTo("CANCELLED");
    }

    // ---- 夹具 ----

    private long submitApplication() throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("projectId", String.valueOf(projectAId));
        body.put("offerId", String.valueOf(offerId));
        body.put("requestedAmount", APPROVED_AMOUNT);
        body.put("rentalDurationHours", RENTAL_DURATION_HOURS);
        HttpResponse<String> response = post("/api/v1/teams/" + teamAId + "/applications",
                objectMapper.writeValueAsString(body), accounts.login(MEMBER_USERNAME));
        assertThat(response.statusCode()).as("提交夹具应返回 201，实得 %s", response.body()).isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
    }

    private int approveApplication(long applicationId) throws Exception {
        return post("/api/v1/applications/" + applicationId + "/decisions",
                decisionBody("APPROVE", null), accounts.login(OWNER_A_USERNAME)).statusCode();
    }

    private int returnApplication(long applicationId) throws Exception {
        return post("/api/v1/applications/" + applicationId + "/decisions",
                decisionBody("RETURN", "材料不全，请补充方案"), accounts.login(OWNER_A_USERNAME)).statusCode();
    }

    private int registerExpense(long applicationId) throws Exception {
        Map<String, Object> item = new HashMap<>();
        item.put("name", "算力费用");
        item.put("amount", EXPENSE_ITEM_AMOUNT);
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(item);
        List<Map<String, String>> evidences = new ArrayList<>();
        evidences.add(Map.of("evidenceUrl", EVIDENCE_URL));
        Map<String, Object> body = new HashMap<>();
        body.put("items", items);
        body.put("evidences", evidences);
        return post("/api/v1/applications/" + applicationId + "/expense",
                objectMapper.writeValueAsString(body), accounts.login(MEMBER_USERNAME)).statusCode();
    }

    private String decisionBody(String action, String reason) throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("action", action);
        if (reason != null) {
            body.put("reason", reason);
        }
        return objectMapper.writeValueAsString(body);
    }

    private long newTeam(String name, Long ownerAccountId) {
        jdbcTemplate.update("INSERT INTO team (name, owner_account_id) VALUES (?, ?)", name, ownerAccountId);
        return jdbcTemplate.queryForObject("SELECT id FROM team WHERE name = ?", Long.class, name);
    }

    private long newProject(String name, long teamId) {
        jdbcTemplate.update("INSERT INTO project (name, team_id) VALUES (?, ?)", name, teamId);
        return jdbcTemplate.queryForObject("SELECT id FROM project WHERE name = ?", Long.class, name);
    }

    private long insertMembership(long teamId, long accountId) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, 'ACTIVE')",
                teamId, accountId);
        return membershipIdOf(teamId, accountId);
    }

    private void markAdmin(Long accountId) {
        jdbcTemplate.update("UPDATE account SET is_admin = TRUE WHERE id = ?", accountId);
    }

    /** 写入一条按卡计费的完整报价（有固定费用与必收项），返回方案编号。 */
    private long insertOfferWithQuote() {
        String platformSource = "https://remove-member-platform.example/seq";
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('移除成员平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/remove-member-a100";
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://remove-member-platform.example/a100-8";
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, 'https://remove-member-platform.example/a100-8/order',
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

    // ---- 数据库回查 ----

    private long membershipIdOf(long teamId, long accountId) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM team_membership WHERE team_id = ? AND account_id = ?",
                Long.class, teamId, accountId);
    }

    private String membershipStatus(long membershipId) {
        return jdbcTemplate.queryForObject("SELECT status FROM team_membership WHERE id = ?",
                String.class, membershipId);
    }

    private Timestamp membershipCreatedAt() {
        return jdbcTemplate.queryForObject("SELECT created_at FROM team_membership WHERE id = ?",
                Timestamp.class, membershipId);
    }

    private String applicationStatus(long applicationId) {
        return jdbcTemplate.queryForObject("SELECT status FROM compute_application WHERE id = ?",
                String.class, applicationId);
    }

    private Long applicantOf(long applicationId) {
        return jdbcTemplate.queryForObject("SELECT applicant_account_id FROM compute_application WHERE id = ?",
                Long.class, applicationId);
    }

    private Long handlerOf(long applicationId) {
        return jdbcTemplate.queryForObject("SELECT handler_account_id FROM compute_application WHERE id = ?",
                Long.class, applicationId);
    }

    private BigDecimal approvedAmountOf(long applicationId) {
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
                BigDecimal.class, teamAId, projectAId);
    }

    private long approvalRecordCount(long applicationId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM approval_record WHERE application_id = ?", Long.class, applicationId);
        return count == null ? 0L : count;
    }

    private Object approvalColumnOf(long applicationId, String action, String column) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM approval_record WHERE application_id = ? AND action = ?",
                Object.class, applicationId, action);
    }

    private List<Map<String, Object>> allRows(String sql) {
        return jdbcTemplate.queryForList(sql);
    }

    private Map<String, Object> singleRow(String sql) {
        return jdbcTemplate.queryForMap(sql);
    }

    // ---- HTTP ----

    private HttpResponse<String> post(String path, String jsonBody, String sessionId) throws Exception {
        HttpRequest.BodyPublisher body = jsonBody == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(jsonBody);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(accounts.url(path)))
                .header("Content-Type", "application/json")
                .POST(body);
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

    private JsonNode findMemberRow(JsonNode page, long expectedMembershipId) {
        for (JsonNode item : page.path("items")) {
            if (item.path("id").asLong() == expectedMembershipId) {
                return item;
            }
        }
        throw new AssertionError("成员列表中没有编号为 " + expectedMembershipId + " 的关系：" + page);
    }

    private void assertError(HttpResponse<String> response, int expectedStatus, String expectedCode)
            throws Exception {
        assertThat(response.statusCode()).as("期望 %s，实得 %s", expectedStatus, response.body())
                .isEqualTo(expectedStatus);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).as("期望错误码 %s，实得 %s", expectedCode, response.body())
                .isEqualTo(expectedCode);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }
}
