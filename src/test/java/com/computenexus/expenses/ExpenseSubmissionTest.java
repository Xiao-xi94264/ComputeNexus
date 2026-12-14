package com.computenexus.expenses;

import com.computenexus.support.AccountSessionFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 02 票验收：在已批准申请下登记多项费用与凭证，保留原占用。
 *
 * <p>真实内嵌容器 + 真实 H2 + Flyway 迁移。身份全部来自真实登录；算力申请由 02 票的真实提交
 * 入口准备，批准走 05 票的真实决策入口，费用登记走本票的提交入口，随后用读取入口回查明细与凭证，
 * 并直接核对迁移后的表（费用登记、费用明细、费用凭证、算力申请状态、两级预算与预算流水）。
 *
 * <p>本票只登记与回查：确认、退回、更正、追加审批与结算由后续票处理，验收中据此确认两级占用、
 * 已确认支出与预算流水都保持批准后的原值，且失败请求不留半条记录。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExpenseSubmissionTest {

    private static final String OWNER_A_USERNAME = "exp-sub-owner-a";

    private static final String MEMBER_A1_USERNAME = "exp-sub-member-a1";

    private static final String MEMBER_A2_USERNAME = "exp-sub-member-a2";

    private static final String OWNER_B_USERNAME = "exp-sub-owner-b";

    private static final String UNJOINED_USERNAME = "exp-sub-unjoined";

    private static final String TEAM_A_NAME = "费用登记团队A";

    private static final String TEAM_B_NAME = "费用登记团队B";

    /** 申请金额与批准金额：两级占用都等于该值。 */
    private static final String REQUESTED_AMOUNT = "1894.00";

    private static final String RENTAL_DURATION_HOURS = "24";

    private static final String COMPUTE_ITEM_NAME = "算力费用";

    private static final String STORAGE_ITEM_NAME = "存储费用";

    private static final String TRAFFIC_ITEM_NAME = "流量费用";

    /** 三项明细合计 1600.75，低于批准额度，因此不影响占用。 */
    private static final String COMPUTE_ITEM_AMOUNT = "1200.50";

    private static final String STORAGE_ITEM_AMOUNT = "300.00";

    private static final String TRAFFIC_ITEM_AMOUNT = "100.25";

    private static final String TOTAL_AMOUNT = "1600.75";

    private static final String EVIDENCE_URL_ONE = "https://billing.example/expense-02-1.png";

    private static final String EVIDENCE_URL_TWO = "https://billing.example/expense-02-2.pdf";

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
        projectA1Id = newProject("费用登记项目A1", teamAId);

        insertMembership(teamAId, memberA1Id);
        insertMembership(teamAId, accountId(MEMBER_A2_USERNAME));
        insertMembership(teamBId, ownerBId);

        jdbcTemplate.update("INSERT INTO team_budget (team_id, currency, total_budget) VALUES (?, 'CNY', 10000.00)",
                teamAId);
        jdbcTemplate.update("INSERT INTO project_budget (team_id, project_id, project_limit) VALUES (?, ?, 5000.00)",
                teamAId, projectA1Id);

        offerId = insertOfferWithQuote();
    }

    @AfterEach
    void cleanTables() {
        // 子表先删：流水引用费用登记，费用明细与凭证引用费用登记，费用登记引用算力申请。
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
    void approvedApplicationRecordsItemsEvidenceAndKeepsOccupation() throws Exception {
        long applicationId = approvedApplication();
        List<Map<String, Object>> transactionsBefore = budgetTransactionsOf(applicationId);

        // 提交：三项明细与两张凭证。
        HttpResponse<String> response = post(expensePath(applicationId),
                expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE, EVIDENCE_URL_TWO)),
                accounts.login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("费用登记应成功返回 201").isEqualTo(201);
        JsonNode data = dataOf(response);

        // 响应即一份费用登记：编号、合计、币种、登记人、待费用确认状态与模拟业务数据标记。
        long expenseId = data.path("expenseId").asLong();
        assertThat(expenseId).isPositive();
        assertThat(data.path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(data.path("registrarAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(data.path("registrarUsername").asText()).isEqualTo(MEMBER_A1_USERNAME);
        assertThat(data.path("currency").asText()).isEqualTo("CNY");
        assertThat(data.path("actualAmount").decimalValue()).isEqualByComparingTo(TOTAL_AMOUNT);
        assertThat(data.path("status").asText()).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(data.path("recordedAt").asText()).isNotBlank();
        assertThat(data.path("simulatedBusinessData").asBoolean()).isFalse();

        // 明细按提交顺序返回，金额逐项可核对。
        JsonNode items = data.path("items");
        assertThat(items).hasSize(3);
        assertThat(items.get(0).path("name").asText()).isEqualTo(COMPUTE_ITEM_NAME);
        assertThat(items.get(0).path("amount").decimalValue()).isEqualByComparingTo(COMPUTE_ITEM_AMOUNT);
        assertThat(items.get(1).path("name").asText()).isEqualTo(STORAGE_ITEM_NAME);
        assertThat(items.get(1).path("amount").decimalValue()).isEqualByComparingTo(STORAGE_ITEM_AMOUNT);
        assertThat(items.get(2).path("name").asText()).isEqualTo(TRAFFIC_ITEM_NAME);
        assertThat(items.get(2).path("amount").decimalValue()).isEqualByComparingTo(TRAFFIC_ITEM_AMOUNT);

        // 凭证按提交顺序返回。
        JsonNode evidences = data.path("evidences");
        assertThat(evidences).hasSize(2);
        assertThat(evidences.get(0).path("evidenceUrl").asText()).isEqualTo(EVIDENCE_URL_ONE);
        assertThat(evidences.get(1).path("evidenceUrl").asText()).isEqualTo(EVIDENCE_URL_TWO);
        assertThat(evidences.get(0).path("recordedAt").asText()).isNotBlank();

        // 数据库：一份登记、三项明细（合计等于实际费用）、两张凭证；币种取自申请。
        assertThat(expenseCount()).isEqualTo(1);
        assertThat(savedExpenseColumn(expenseId, "status")).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(savedExpenseColumn(expenseId, "currency")).isEqualTo("CNY");
        assertThat(savedExpenseAmount(expenseId)).isEqualByComparingTo(TOTAL_AMOUNT);
        assertThat(((Number) savedExpenseColumnAsNumber(expenseId, "registrar_account_id")).longValue())
                .isEqualTo(memberA1Id);
        assertThat(((Number) savedExpenseColumnAsNumber(expenseId, "application_id")).longValue())
                .isEqualTo(applicationId);
        assertThat(expenseItemCount(expenseId)).isEqualTo(3);
        assertThat(expenseItemSum(expenseId)).isEqualByComparingTo(TOTAL_AMOUNT);
        assertThat(evidenceCount(expenseId)).isEqualTo(2);

        // 申请进入待费用确认，批准金额与占用保持批准后的值。
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(applicationApprovedAmount(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertOccupancyUnchanged();

        // 预算流水没有新增：本票不写流水。
        assertThat(budgetTransactionsOf(applicationId)).isEqualTo(transactionsBefore);
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(2);

        // 读取入口同源：明细、凭证、合计与状态与提交响应一致。
        JsonNode readBack = dataOf(get(expensePath(applicationId), accounts.login(MEMBER_A1_USERNAME)));
        assertThat(readBack.path("expenseId").asLong()).isEqualTo(expenseId);
        assertThat(readBack.path("actualAmount").decimalValue()).isEqualByComparingTo(TOTAL_AMOUNT);
        assertThat(readBack.path("status").asText()).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(readBack.path("items")).hasSize(3);
        assertThat(readBack.path("items").get(2).path("name").asText()).isEqualTo(TRAFFIC_ITEM_NAME);
        assertThat(readBack.path("evidences")).hasSize(2);

        // 所属团队负责人同样可回查这笔登记。
        JsonNode ownerView = dataOf(get(expensePath(applicationId), accounts.login(OWNER_A_USERNAME)));
        assertThat(ownerView.path("expenseId").asLong()).isEqualTo(expenseId);
        assertThat(ownerView.path("registrarUsername").asText()).isEqualTo(MEMBER_A1_USERNAME);
    }

    @Test
    void secondSubmissionReturnsExpenseExistsAndKeepsSingleRecord() throws Exception {
        long applicationId = approvedApplication();
        HttpResponse<String> first = post(expensePath(applicationId),
                expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)), accounts.login(MEMBER_A1_USERNAME));
        assertThat(first.statusCode()).isEqualTo(201);
        long expenseId = dataOf(first).path("expenseId").asLong();

        // 重复登记：先于状态校验命中「一笔申请至多一份登记」，返回 EXPENSE_EXISTS。
        HttpResponse<String> second = post(expensePath(applicationId),
                expenseBody(List.of(item("追加费用", "1.00")), List.of(EVIDENCE_URL_TWO)),
                accounts.login(MEMBER_A1_USERNAME));
        assertError(second, 409, "EXPENSE_EXISTS");

        // 只有一份登记与首次的明细、凭证；金额与状态不被第二次提交改写。
        assertThat(expenseCount()).isEqualTo(1);
        assertThat(expenseItemCount(expenseId)).isEqualTo(3);
        assertThat(expenseItemSum(expenseId)).isEqualByComparingTo(TOTAL_AMOUNT);
        assertThat(evidenceCount(expenseId)).isEqualTo(1);
        assertThat(savedExpenseAmount(expenseId)).isEqualByComparingTo(TOTAL_AMOUNT);
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertOccupancyUnchanged();

        // 数据库唯一约束兜底：绕过入口直接写第二份同申请登记会被拒绝。
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO expense (application_id, registrar_account_id, currency, actual_amount, status, recorded_at)
                VALUES (?, ?, 'CNY', 1.00, 'PENDING_EXPENSE_CONFIRMATION', ?)
                """, applicationId, memberA1Id, Timestamp.valueOf(LocalDateTime.now())))
                .isInstanceOf(DataAccessException.class);
        assertThat(expenseCount()).isEqualTo(1);
    }

    @Test
    void onlyApprovedApplicationAcceptsExpense() throws Exception {
        long pendingApplicationId = submitPendingApplication();

        // 待审批：未批准，拒绝登记且不改变申请状态。
        assertError(post(expensePath(pendingApplicationId),
                expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)), accounts.login(MEMBER_A1_USERNAME)),
                409, "INVALID_TRANSITION");
        assertThat(expenseCount()).isZero();
        assertThat(applicationStatus(pendingApplicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");

        // 已拒绝同为终态：同样拒绝，且不产生登记。
        long rejectedApplicationId = submitPendingApplication();
        HttpResponse<String> rejection = post(decisionPath(rejectedApplicationId),
                decisionBody("REJECT", "方案与项目需求不符"), accounts.login(OWNER_A_USERNAME));
        assertThat(rejection.statusCode()).isEqualTo(200);

        assertError(post(expensePath(rejectedApplicationId),
                expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)), accounts.login(MEMBER_A1_USERNAME)),
                409, "INVALID_TRANSITION");
        assertThat(expenseCount()).isZero();
        assertThat(applicationStatus(rejectedApplicationId)).isEqualTo("REJECTED");
    }

    @Test
    void invalidExpenseInputIsRejectedWithoutPartialWrite() throws Exception {
        long applicationId = approvedApplication();

        // 金额问题统一 422 INVALID_AMOUNT：零元、负数、超过两位小数、缺失、非数字。
        assertError(post(expensePath(applicationId), expenseBody(List.of(item(COMPUTE_ITEM_NAME, "0.00")),
                List.of(EVIDENCE_URL_ONE)), accounts.login(MEMBER_A1_USERNAME)), 422, "INVALID_AMOUNT");
        assertError(post(expensePath(applicationId), expenseBody(List.of(item(COMPUTE_ITEM_NAME, "-1.00")),
                List.of(EVIDENCE_URL_ONE)), accounts.login(MEMBER_A1_USERNAME)), 422, "INVALID_AMOUNT");
        assertError(post(expensePath(applicationId), expenseBody(List.of(item(COMPUTE_ITEM_NAME, "10.005")),
                List.of(EVIDENCE_URL_ONE)), accounts.login(MEMBER_A1_USERNAME)), 422, "INVALID_AMOUNT");
        assertError(post(expensePath(applicationId), expenseBody(List.of(item(COMPUTE_ITEM_NAME, null)),
                List.of(EVIDENCE_URL_ONE)), accounts.login(MEMBER_A1_USERNAME)), 422, "INVALID_AMOUNT");
        assertError(post(expensePath(applicationId), expenseBody(List.of(item(COMPUTE_ITEM_NAME, "abc")),
                List.of(EVIDENCE_URL_ONE)), accounts.login(MEMBER_A1_USERNAME)), 422, "INVALID_AMOUNT");

        // 结构性输入问题 400 INVALID_INPUT：无明细、明细缺名称、凭证链接缺失或重复。
        assertError(post(expensePath(applicationId), expenseBody(List.of(), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 400, "INVALID_INPUT");
        assertError(post(expensePath(applicationId),
                objectMapper.writeValueAsString(Map.of("evidences", List.of(Map.of("evidenceUrl", EVIDENCE_URL_ONE)))),
                accounts.login(MEMBER_A1_USERNAME)), 400, "INVALID_INPUT");
        assertError(post(expensePath(applicationId), expenseBody(List.of(item(" ", "10.00")),
                List.of(EVIDENCE_URL_ONE)), accounts.login(MEMBER_A1_USERNAME)), 400, "INVALID_INPUT");
        assertError(post(expensePath(applicationId), expenseBody(standardItems(), List.of(" ")),
                accounts.login(MEMBER_A1_USERNAME)), 400, "INVALID_INPUT");
        // 同一凭证链接重复提交按结构性输入拒绝，不静默丢弃。
        assertError(post(expensePath(applicationId),
                expenseBody(List.of(item(COMPUTE_ITEM_NAME, "10.00")), List.of(EVIDENCE_URL_ONE, EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 400, "INVALID_INPUT");

        // 任一失败都不留半条记录：无登记、无明细、无凭证，申请仍已批准，占用不变。
        assertThat(expenseCount()).isZero();
        assertThat(countOf("expense_item")).isZero();
        assertThat(countOf("expense_evidence")).isZero();
        assertThat(applicationStatus(applicationId)).isEqualTo("APPROVED");
        assertOccupancyUnchanged();
    }

    @Test
    void expenseSubmissionReusesApplicationScopeAndAuthGuard() throws Exception {
        long applicationId = approvedApplication();

        // 未登录 401；同队另一名普通成员、其他团队负责人与无团队身份一律按申请不可见 404。
        assertError(post(expensePath(applicationId), expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)), null),
                401, "AUTH_REQUIRED");
        assertError(post(expensePath(applicationId), expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A2_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(expensePath(applicationId), expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)),
                accounts.login(OWNER_B_USERNAME)), 404, "APPLICATION_NOT_FOUND");
        assertError(post(expensePath(applicationId), expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)),
                accounts.login(UNJOINED_USERNAME)), 404, "APPLICATION_NOT_FOUND");

        // 所属团队负责人可见，但未接手仍在职成员的申请：按无操作权限 403 拒绝，不按不可见处理。
        assertError(post(expensePath(applicationId), expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)),
                accounts.login(OWNER_A_USERNAME)), 403, "FORBIDDEN");

        // 不存在与非法编号同样按不可见处理，响应与未知编号一致。
        HttpResponse<String> unknown = post(expensePath(9_999_999L),
                expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)), accounts.login(MEMBER_A1_USERNAME));
        assertError(unknown, 404, "APPLICATION_NOT_FOUND");
        assertError(post("/api/v1/applications/abc/expense",
                expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)), accounts.login(MEMBER_A1_USERNAME)),
                404, "APPLICATION_NOT_FOUND");

        // 全部失败后没有登记，申请仍已批准，占用不变。
        assertThat(expenseCount()).isZero();
        assertThat(applicationStatus(applicationId)).isEqualTo("APPROVED");
        assertOccupancyUnchanged();
    }

    @Test
    void teamOwnerCannotRegisterForAnActiveMembersApplication() throws Exception {
        long applicationId = approvedApplication();

        // 规格第 1、2 节：负责人在接手离队申请后才代为登记；仍在职成员的申请由其本人登记。
        assertError(post(expensePath(applicationId),
                expenseBody(List.of(item(COMPUTE_ITEM_NAME, "75.00")), List.of(EVIDENCE_URL_ONE)),
                accounts.login(OWNER_A_USERNAME)), 403, "FORBIDDEN");

        // 拒绝后没有登记，申请仍已批准，占用保持批准金额。
        assertThat(expenseCount()).isZero();
        assertThat(applicationStatus(applicationId)).isEqualTo("APPROVED");
        assertOccupancyUnchanged();
    }

    @Test
    void ownerRegistersAfterTakingOverDepartedMembersApplication() throws Exception {
        long applicationId = approvedApplication();
        String applicationPath = "/api/v1/applications/" + applicationId;
        String expensePath = expensePath(applicationId);
        String ownerSession = accounts.login(OWNER_A_USERNAME);
        String memberSession = accounts.login(MEMBER_A1_USERNAME);
        String otherOwnerSession = accounts.login(OWNER_B_USERNAME);
        String body = expenseBody(List.of(item(COMPUTE_ITEM_NAME, "75.00")), List.of(EVIDENCE_URL_ONE));
        List<Map<String, Object>> transactionsBefore = budgetTransactionsOf(applicationId);

        removeApplicant(ownerSession);
        JsonNode handedOver = dataOf(get(applicationPath, ownerSession));
        assertThat(handedOver.path("applicantAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(handedOver.path("handlerAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(handedOver.path("status").asText()).isEqualTo("APPROVED");
        assertError(get(expensePath, ownerSession), 404, "EXPENSE_NOT_FOUND");

        assertError(post(expensePath, body, memberSession), 404, "APPLICATION_NOT_FOUND");
        assertError(post(expensePath, body, otherOwnerSession), 404, "APPLICATION_NOT_FOUND");

        HttpResponse<String> response = post(expensePath, body, ownerSession);
        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode data = dataOf(response);
        assertThat(data.path("expenseId").asLong()).isPositive();
        assertThat(data.path("registrarAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(data.path("originalRegistrarAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(data.path("registrarUsername").asText()).isEqualTo(OWNER_A_USERNAME);
        assertThat(data.path("actualAmount").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(dataOf(get(expensePath, ownerSession))).isEqualTo(data);
        assertError(get(expensePath, memberSession), 404, "EXPENSE_NOT_FOUND");
        assertError(get(expensePath, otherOwnerSession), 404, "EXPENSE_NOT_FOUND");

        JsonNode application = dataOf(get(applicationPath, ownerSession));
        assertThat(application.path("applicantAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(application.path("handlerAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(application.path("status").asText()).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(expenseCount()).isEqualTo(1);
        assertOccupancyUnchanged();
        assertThat(budgetTransactionsOf(applicationId)).isEqualTo(transactionsBefore);
    }

    private void removeApplicant(String ownerSession) throws Exception {
        long membershipId = jdbcTemplate.queryForObject(
                "SELECT id FROM team_membership WHERE team_id = ? AND account_id = ?",
                Long.class, teamAId, memberA1Id);
        HttpResponse<String> response = post("/api/v1/teams/" + teamAId + "/members/" + membershipId + "/removal",
                "{}", ownerSession);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(dataOf(response).path("status").asText()).isEqualTo("REMOVED");
    }

    // ---- 夹具 ----

    /** 提交并批准一笔申请，返回已批准的申请编号。 */
    private long approvedApplication() throws Exception {
        long applicationId = submitPendingApplication();
        HttpResponse<String> approval = post(decisionPath(applicationId), decisionBody("APPROVE", null),
                accounts.login(OWNER_A_USERNAME));
        assertThat(approval.statusCode()).as("夹具批准应成功").isEqualTo(200);
        assertThat(applicationStatus(applicationId)).isEqualTo("APPROVED");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        return applicationId;
    }

    private long submitPendingApplication() throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("projectId", String.valueOf(projectA1Id));
        body.put("offerId", String.valueOf(offerId));
        body.put("requestedAmount", REQUESTED_AMOUNT);
        body.put("rentalDurationHours", RENTAL_DURATION_HOURS);
        HttpResponse<String> response = post("/api/v1/teams/" + teamAId + "/applications",
                objectMapper.writeValueAsString(body), accounts.login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("夹具提交应成功返回 201").isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
    }

    private List<Map<String, String>> standardItems() {
        return List.of(item(COMPUTE_ITEM_NAME, COMPUTE_ITEM_AMOUNT),
                item(STORAGE_ITEM_NAME, STORAGE_ITEM_AMOUNT),
                item(TRAFFIC_ITEM_NAME, TRAFFIC_ITEM_AMOUNT));
    }

    private Map<String, String> item(String name, String amount) {
        Map<String, String> item = new HashMap<>();
        item.put("name", name);
        if (amount != null) {
            item.put("amount", amount);
        }
        return item;
    }

    private String expenseBody(List<Map<String, String>> items, List<String> evidenceUrls) throws Exception {
        List<Map<String, String>> evidences = new ArrayList<>();
        for (String url : evidenceUrls) {
            evidences.add(Map.of("evidenceUrl", url));
        }
        Map<String, Object> body = new HashMap<>();
        body.put("items", items);
        body.put("evidences", evidences);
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

    private void insertMembership(long teamId, long accountId) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, 'ACTIVE')",
                teamId, accountId);
    }

    /** 写入一条按卡计费的完整报价（有固定费用与必收项），返回方案编号。 */
    private long insertOfferWithQuote() {
        int seq = ++offerSequence;
        String platformSource = "https://expense-sub-platform.example/seq-" + seq;
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('费用登记平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/expense-sub-a100-" + seq;
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://expense-sub-platform.example/a100-8-" + seq;
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, 'https://expense-sub-platform.example/a100-8/order',
                        'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId, offerSource);
        long offer = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class, offerSource);
        // 核验时间取当前时刻附近、有效期留足余量，避免测试随日期推移因报价过期而失败。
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

    private void assertOccupancyUnchanged() throws Exception {
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("0.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("0.00");

        // 复用预算查询入口：可用预算与项目剩余额度仍等于批准后的值。
        JsonNode teamBudget = dataOf(get("/api/v1/teams/" + teamAId + "/budget",
                accounts.login(OWNER_A_USERNAME)));
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamBudget.path("confirmedExpense").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("8106.00");
        JsonNode projectBudget = dataOf(get("/api/v1/teams/" + teamAId + "/projects/" + projectA1Id + "/budget",
                accounts.login(OWNER_A_USERNAME)));
        assertThat(projectBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectBudget.path("confirmedExpense").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(projectBudget.path("remainingLimit").decimalValue()).isEqualByComparingTo("3106.00");
    }

    private BigDecimal teamOccupiedBudget() {
        return jdbcTemplate.queryForObject("SELECT occupied_budget FROM team_budget WHERE team_id = ?",
                BigDecimal.class, teamAId);
    }

    private BigDecimal teamConfirmedExpense() {
        return jdbcTemplate.queryForObject("SELECT confirmed_expense FROM team_budget WHERE team_id = ?",
                BigDecimal.class, teamAId);
    }

    private BigDecimal projectOccupiedBudget() {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM project_budget WHERE team_id = ? AND project_id = ?",
                BigDecimal.class, teamAId, projectA1Id);
    }

    private BigDecimal projectConfirmedExpense() {
        return jdbcTemplate.queryForObject(
                "SELECT confirmed_expense FROM project_budget WHERE team_id = ? AND project_id = ?",
                BigDecimal.class, teamAId, projectA1Id);
    }

    private List<Map<String, Object>> budgetTransactionsOf(long applicationId) {
        return jdbcTemplate.queryForList("""
                SELECT operation_no, team_id, project_id, compute_application_id, budget_object,
                       change_type, amount_before, amount_after, recorded_at
                FROM budget_transaction
                WHERE compute_application_id = ?
                ORDER BY id
                """, applicationId);
    }

    private long budgetTransactionCount(long applicationId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM budget_transaction WHERE compute_application_id = ?", Long.class, applicationId);
        return count == null ? 0L : count;
    }

    private String applicationStatus(long applicationId) {
        return jdbcTemplate.queryForObject("SELECT status FROM compute_application WHERE id = ?",
                String.class, applicationId);
    }

    private BigDecimal applicationApprovedAmount(long applicationId) {
        return jdbcTemplate.queryForObject("SELECT approved_amount FROM compute_application WHERE id = ?",
                BigDecimal.class, applicationId);
    }

    private long expenseCount() {
        return countOf("expense");
    }

    private long countOf(String table) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return count == null ? 0L : count;
    }

    private String savedExpenseColumn(long expenseId, String column) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM expense WHERE id = ?",
                String.class, expenseId);
    }

    private Object savedExpenseColumnAsNumber(long expenseId, String column) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM expense WHERE id = ?",
                Object.class, expenseId);
    }

    private BigDecimal savedExpenseAmount(long expenseId) {
        return jdbcTemplate.queryForObject("SELECT actual_amount FROM expense WHERE id = ?",
                BigDecimal.class, expenseId);
    }

    private long expenseItemCount(long expenseId) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM expense_item WHERE expense_id = ?",
                Long.class, expenseId);
        return count == null ? 0L : count;
    }

    private BigDecimal expenseItemSum(long expenseId) {
        return jdbcTemplate.queryForObject("SELECT SUM(amount) FROM expense_item WHERE expense_id = ?",
                BigDecimal.class, expenseId);
    }

    private long evidenceCount(long expenseId) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM expense_evidence WHERE expense_id = ?",
                Long.class, expenseId);
        return count == null ? 0L : count;
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    // ---- HTTP ----

    private String expensePath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/expense";
    }

    private String decisionPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/decisions";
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
