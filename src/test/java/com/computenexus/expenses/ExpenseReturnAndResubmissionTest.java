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
 * 03 票验收：负责人退回待费用确认的登记并保留原因，原登记人用原编号重提。
 *
 * <p>真实内嵌容器 + 真实 H2 + Flyway 迁移，全部走 HTTP：真实登录、经提交入口建申请、
 * 经决策入口批准 100.00、经登记入口提交合计 75.00 的费用与凭证，再经本票的退回与重提入口
 * 验证状态流转、原因保留与原编号复用。退回后算力申请仍待费用确认，两级占用、已确认支出
 * 与预算流水保持原值；失败用例同时核对登记、明细、凭证与两级预算均无部分写入。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExpenseReturnAndResubmissionTest {

    private static final String OWNER_A_USERNAME = "exp-return-owner-a";

    private static final String MEMBER_A1_USERNAME = "exp-return-member-a1";

    private static final String MEMBER_A2_USERNAME = "exp-return-member-a2";

    private static final String OWNER_B_USERNAME = "exp-return-owner-b";

    private static final String UNJOINED_USERNAME = "exp-return-unjoined";

    private static final String TEAM_A_NAME = "费用退回团队A";

    private static final String TEAM_B_NAME = "费用退回团队B";

    private static final String PROJECT_A1_NAME = "费用退回项目A1";

    /** 申请与批准金额：退回与重提全程两级占用都等于该值。 */
    private static final String APPROVED_AMOUNT = "100.00";

    private static final String RENTAL_DURATION_HOURS = "100";

    private static final String UNIT_PRICE = "0.50";

    private static final String FIXED_FEE = "20.00";

    private static final String MANDATORY_FEE = "10.00";

    private static final String TEAM_TOTAL_BUDGET = "1000.00";

    private static final String PROJECT_LIMIT = "500.00";

    /** 初始登记的费用合计：低于批准额度。 */
    private static final String COMPUTE_ITEM_AMOUNT = "50.00";

    private static final String STORAGE_ITEM_AMOUNT = "25.00";

    private static final String COMPUTE_ITEM_NAME = "算力费用";

    private static final String STORAGE_ITEM_NAME = "存储费用";

    private static final String ACTUAL_AMOUNT = "75.00";

    /** 重提后的费用合计。 */
    private static final String RESUBMITTED_COMPUTE_AMOUNT = "40.00";

    private static final String RESUBMITTED_STORAGE_AMOUNT = "30.00";

    private static final String RESUBMITTED_TOTAL = "70.00";

    private static final String EVIDENCE_URL_ONE = "https://billing.example/expense-03-1.png";

    private static final String EVIDENCE_URL_TWO = "https://billing.example/expense-03-2.pdf";

    private static final String RESUBMITTED_EVIDENCE_URL = "https://billing.example/expense-03-fixed.pdf";

    private static final String RETURN_REASON = "凭证缺少金额页，请补充后重提";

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
        projectA1Id = newProject(PROJECT_A1_NAME, teamAId);

        insertMembership(teamAId, memberA1Id);
        insertMembership(teamAId, accountId(MEMBER_A2_USERNAME));
        insertMembership(teamBId, ownerBId);

        jdbcTemplate.update("INSERT INTO team_budget (team_id, currency, total_budget) VALUES (?, 'CNY', ?)",
                teamAId, new BigDecimal(TEAM_TOTAL_BUDGET));
        jdbcTemplate.update("INSERT INTO project_budget (team_id, project_id, project_limit) VALUES (?, ?, ?)",
                teamAId, projectA1Id, new BigDecimal(PROJECT_LIMIT));

        offerId = insertOfferWithQuote();
    }

    @AfterEach
    void cleanTables() {
        // 子表先删：流水引用费用登记，明细与凭证引用费用登记，费用登记引用算力申请。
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
    void ownerReturnsPendingExpenseAndKeepsApplicationPendingConfirmation() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId);

        HttpResponse<String> response = post(returnPath(expenseId), returnBody(RETURN_REASON),
                accounts.login(OWNER_A_USERNAME));
        assertThat(response.statusCode()).as("退回应成功，实得 %s", response.body()).isEqualTo(200);
        JsonNode data = dataOf(response);
        assertThat(data.path("expenseId").asLong()).isEqualTo(expenseId);
        assertThat(data.path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(data.path("status").asText()).isEqualTo("PENDING_REVISION");
        assertThat(data.path("returnReason").asText()).isEqualTo(RETURN_REASON);

        // 原因落库，登记转待修改；登记编号、登记人与记录时间不变。
        assertThat(expenseStatus(expenseId)).isEqualTo("PENDING_REVISION");
        assertThat(expenseColumn(expenseId, "return_reason")).isEqualTo(RETURN_REASON);
        assertThat(expenseColumnAsLong(expenseId, "registrar_account_id")).isEqualTo(memberA1Id);

        // 原因回查：读取入口返回同一退回原因与待修改状态。
        JsonNode detail = dataOf(get("/api/v1/applications/" + applicationId + "/expense",
                accounts.login(OWNER_A_USERNAME)));
        assertThat(detail.path("status").asText()).isEqualTo("PENDING_REVISION");
        assertThat(detail.path("returnReason").asText()).isEqualTo(RETURN_REASON);

        // 算力申请仍待费用确认，两级占用、已确认支出与流水保持原值。
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("0.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("0.00");
        assertThat(budgetTransactionsOf(applicationId)).hasSize(2);

        // 退回不改动明细与凭证。
        assertThat(expenseItemCount(expenseId)).isEqualTo(2);
        assertThat(expenseEvidenceCount(expenseId)).isEqualTo(2);
    }

    @Test
    void applicantResubmitsWithOriginalNumberAndReturnsToPendingConfirmation() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId);
        assertThat(returnExpense(expenseId, RETURN_REASON).statusCode()).isEqualTo(200);

        HttpResponse<String> response = put(resubmissionPath(expenseId),
                expenseBody(List.of(item(COMPUTE_ITEM_NAME, RESUBMITTED_COMPUTE_AMOUNT),
                        item(STORAGE_ITEM_NAME, RESUBMITTED_STORAGE_AMOUNT)),
                        List.of(RESUBMITTED_EVIDENCE_URL)),
                accounts.login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("重提应成功，实得 %s", response.body()).isEqualTo(200);
        JsonNode data = dataOf(response);
        assertThat(data.path("expenseId").asLong()).as("重沿用原登记编号").isEqualTo(expenseId);
        assertThat(data.path("status").asText()).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(data.path("actualAmount").decimalValue()).isEqualByComparingTo(RESUBMITTED_TOTAL);

        // 原登记替换为新明细与新凭证：旧明细与旧凭证被整体替换，登记编号不变。
        assertThat(expenseItemCount(expenseId)).isEqualTo(2);
        List<String> itemNames = jdbcTemplate.queryForList(
                "SELECT name FROM expense_item WHERE expense_id = ? ORDER BY id", String.class, expenseId);
        assertThat(itemNames).containsExactly(COMPUTE_ITEM_NAME, STORAGE_ITEM_NAME);
        List<BigDecimal> itemAmounts = jdbcTemplate.queryForList(
                "SELECT amount FROM expense_item WHERE expense_id = ? ORDER BY id", BigDecimal.class, expenseId);
        assertThat(itemAmounts).usingRecursiveFieldByFieldElementComparator()
                .containsExactly(new BigDecimal(RESUBMITTED_COMPUTE_AMOUNT),
                        new BigDecimal(RESUBMITTED_STORAGE_AMOUNT));
        assertThat(expenseEvidenceUrls(expenseId)).containsExactly(RESUBMITTED_EVIDENCE_URL);
        assertThat(expenseColumnAsNumber(expenseId, "actual_amount")).isEqualByComparingTo(RESUBMITTED_TOTAL);
        assertThat(expenseColumnAsLong(expenseId, "registrar_account_id")).isEqualTo(memberA1Id);

        // 退回记录保留：重提后原因仍可回查。
        assertThat(expenseColumn(expenseId, "return_reason")).isEqualTo(RETURN_REASON);
        JsonNode detail = dataOf(get("/api/v1/applications/" + applicationId + "/expense",
                accounts.login(OWNER_A_USERNAME)));
        assertThat(detail.path("status").asText()).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(detail.path("returnReason").asText()).isEqualTo(RETURN_REASON);

        // 申请仍待费用确认，两级预算占用、已确认支出与流水保持原值。
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("0.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("0.00");
        List<Map<String, Object>> transactions = budgetTransactionsOf(applicationId);
        assertThat(transactions).hasSize(2);
        // 只有批准时的两条占用流水，退回与重提都不写预算流水。
        Integer occupyCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM budget_transaction
                WHERE compute_application_id = ? AND change_type = 'OCCUPY'
                """, Integer.class, applicationId);
        assertThat(occupyCount).isEqualTo(2);
    }

    @Test
    void handlerOwnerResubmitsDepartedMembersReturnedExpense() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId);
        String ownerSession = accounts.login(OWNER_A_USERNAME);
        String memberSession = accounts.login(MEMBER_A1_USERNAME);
        String otherOwnerSession = accounts.login(OWNER_B_USERNAME);
        String teamPath = "/api/v1/teams/" + teamAId;
        String applicationPath = "/api/v1/applications/" + applicationId;
        String expensePath = applicationPath + "/expense";
        String resubmissionPath = resubmissionPath(expenseId);
        String body = expenseBody(List.of(item(COMPUTE_ITEM_NAME, RESUBMITTED_COMPUTE_AMOUNT),
                item(STORAGE_ITEM_NAME, RESUBMITTED_STORAGE_AMOUNT)), List.of(RESUBMITTED_EVIDENCE_URL));
        List<Map<String, Object>> transactionsBefore = budgetTransactionsOf(applicationId);

        HttpResponse<String> returnResponse = post(returnPath(expenseId), returnBody(RETURN_REASON), ownerSession);
        assertThat(returnResponse.statusCode()).isEqualTo(200);
        JsonNode returned = dataOf(returnResponse);
        assertThat(returned.path("status").asText()).isEqualTo("PENDING_REVISION");
        assertThat(returned.path("registrarAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(returned.path("recordedAt").asText()).isNotBlank();
        assertError(put(resubmissionPath, body, ownerSession), 403, "FORBIDDEN");

        long membershipId = jdbcTemplate.queryForObject(
                "SELECT id FROM team_membership WHERE team_id = ? AND account_id = ?",
                Long.class, teamAId, memberA1Id);
        HttpResponse<String> removal = post(teamPath + "/members/" + membershipId + "/removal", "{}", ownerSession);
        assertThat(removal.statusCode()).isEqualTo(200);
        assertThat(dataOf(removal).path("status").asText()).isEqualTo("REMOVED");
        assertError(put(resubmissionPath, body, memberSession), 404, "EXPENSE_NOT_FOUND");
        assertError(put(resubmissionPath, body, otherOwnerSession), 404, "EXPENSE_NOT_FOUND");
        assertThat(dataOf(get(expensePath, ownerSession))).isEqualTo(returned);

        HttpResponse<String> response = put(resubmissionPath, body, ownerSession);
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode resubmitted = dataOf(response);
        assertThat(resubmitted.path("expenseId").asLong()).isEqualTo(expenseId);
        assertThat(resubmitted.path("status").asText()).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(resubmitted.path("registrarAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(resubmitted.path("registrarUsername").asText()).isEqualTo(OWNER_A_USERNAME);
        assertThat(resubmitted.path("originalRegistrarAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(resubmitted.path("recordedAt")).isEqualTo(returned.path("recordedAt"));
        assertThat(resubmitted.path("returnReason").asText()).isEqualTo(RETURN_REASON);
        assertThat(resubmitted.path("actualAmount").decimalValue()).isEqualByComparingTo(RESUBMITTED_TOTAL);
        assertThat(resubmitted.path("evidences")).hasSize(1);
        assertThat(resubmitted.path("evidences").get(0).path("evidenceUrl").asText())
                .isEqualTo(RESUBMITTED_EVIDENCE_URL);
        assertThat(dataOf(get(expensePath, ownerSession))).isEqualTo(resubmitted);
        assertError(get(expensePath, memberSession), 404, "EXPENSE_NOT_FOUND");
        assertError(get(expensePath, otherOwnerSession), 404, "EXPENSE_NOT_FOUND");

        JsonNode application = dataOf(get(applicationPath, ownerSession));
        assertThat(application.path("applicantAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(application.path("handlerAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(application.path("status").asText()).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        JsonNode teamBudget = dataOf(get(teamPath + "/budget", ownerSession));
        JsonNode projectBudget = dataOf(get(teamPath + "/projects/" + projectA1Id + "/budget", ownerSession));
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(budgetTransactionsOf(applicationId)).isEqualTo(transactionsBefore);
    }

    @Test
    void returnRequiresTeamOwnerAndVisibleExpense() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId);

        // 未登录 401；跨团队负责人、无团队身份与同队非申请人成员按不可见 404；
        // 申请人本人可见但没有退回权，403。
        assertError(post(returnPath(expenseId), returnBody(RETURN_REASON), null), 401, "AUTH_REQUIRED");
        assertError(post(returnPath(expenseId), returnBody(RETURN_REASON), accounts.login(OWNER_B_USERNAME)),
                404, "EXPENSE_NOT_FOUND");
        assertError(post(returnPath(expenseId), returnBody(RETURN_REASON), accounts.login(UNJOINED_USERNAME)),
                404, "EXPENSE_NOT_FOUND");
        assertError(post(returnPath(expenseId), returnBody(RETURN_REASON), accounts.login(MEMBER_A1_USERNAME)),
                403, "FORBIDDEN");
        assertError(post(returnPath(expenseId), returnBody(RETURN_REASON), accounts.login(MEMBER_A2_USERNAME)),
                404, "EXPENSE_NOT_FOUND");

        // 编号不存在或非法同样按不可见处理。
        assertError(post(returnPath(9_999_999L), returnBody(RETURN_REASON), accounts.login(OWNER_A_USERNAME)),
                404, "EXPENSE_NOT_FOUND");
        assertError(post("/api/v1/expenses/abc/return", returnBody(RETURN_REASON),
                accounts.login(OWNER_A_USERNAME)), 404, "EXPENSE_NOT_FOUND");

        // 全部失败后登记仍待费用确认，两级预算不变。
        assertThat(expenseStatus(expenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(budgetTransactionsOf(applicationId)).hasSize(2);
    }

    @Test
    void invalidReturnReasonIsRejectedWithoutPartialWrite() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId);

        // 退回必须带原因：缺失、空白与超长都按 422 INVALID_INPUT 拒绝（规格第 4 节）。
        assertError(post(returnPath(expenseId), returnBody(null), accounts.login(OWNER_A_USERNAME)),
                422, "INVALID_INPUT");
        assertError(post(returnPath(expenseId), returnBody("   "), accounts.login(OWNER_A_USERNAME)),
                422, "INVALID_INPUT");
        assertError(post(returnPath(expenseId), returnBody("因".repeat(513)), accounts.login(OWNER_A_USERNAME)),
                422, "INVALID_INPUT");

        assertThat(expenseStatus(expenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(expenseColumn(expenseId, "return_reason")).isNull();
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);

        // 合法原因即可退回成功，证明拒绝只与原因有关。
        assertThat(returnExpense(expenseId, RETURN_REASON).statusCode()).isEqualTo(200);
    }

    @Test
    void returnAndResubmissionRejectInvalidStates() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId);

        // 未退回的登记不能重提：仍待费用确认，409。
        assertError(put(resubmissionPath(expenseId), expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 409, "INVALID_TRANSITION");

        assertThat(returnExpense(expenseId, RETURN_REASON).statusCode()).isEqualTo(200);

        // 待修改的登记不能重复退回，也不能被确认（结算入口保留，但待修改不在确认校验内）。
        assertError(returnExpense(expenseId, "第二次退回"), 409, "INVALID_TRANSITION");
        assertError(post("/api/v1/expenses/" + expenseId + "/confirmation",
                confirmationBody("confirmation-03-0001"), accounts.login(OWNER_A_USERNAME)),
                409, "INVALID_TRANSITION");
        assertThat(expenseStatus(expenseId)).isEqualTo("PENDING_REVISION");
        assertThat(expenseColumn(expenseId, "operation_no")).isNull();

        // 重提回到待费用确认并正常结算后：重复重提与再次退回都按 409 拒绝。
        assertThat(put(resubmissionPath(expenseId), expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/expenses/" + expenseId + "/confirmation",
                confirmationBody("confirmation-03-0001"), accounts.login(OWNER_A_USERNAME)).statusCode())
                .isEqualTo(200);
        assertError(put(resubmissionPath(expenseId), expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 409, "INVALID_TRANSITION");
        assertError(returnExpense(expenseId, RETURN_REASON), 409, "INVALID_TRANSITION");
        assertThat(expenseStatus(expenseId)).isEqualTo("SETTLED");
        assertThat(applicationStatus(applicationId)).isEqualTo("SETTLED");

        // 结算后的预算：占用清零、已确认支出等于确认金额，重提与退回都不再改变预算。
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(teamConfirmedExpense()).isEqualByComparingTo(ACTUAL_AMOUNT);
    }

    @Test
    void invalidResubmissionIsRejectedWithoutPartialWrite() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId);
        assertThat(returnExpense(expenseId, RETURN_REASON).statusCode()).isEqualTo(200);

        // 金额非法按 422 INVALID_AMOUNT 拒绝：零、负数、超过两位小数、非数字。
        assertError(put(resubmissionPath(expenseId),
                expenseBody(List.of(item(COMPUTE_ITEM_NAME, "0.00")), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 422, "INVALID_AMOUNT");
        assertError(put(resubmissionPath(expenseId),
                expenseBody(List.of(item(COMPUTE_ITEM_NAME, "-1.00")), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 422, "INVALID_AMOUNT");
        assertError(put(resubmissionPath(expenseId),
                expenseBody(List.of(item(COMPUTE_ITEM_NAME, "10.005")), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 422, "INVALID_AMOUNT");
        assertError(put(resubmissionPath(expenseId),
                expenseBody(List.of(item(COMPUTE_ITEM_NAME, "abc")), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 422, "INVALID_AMOUNT");

        // 结构性输入问题按 400 INVALID_INPUT 拒绝：无明细、空白名称、空白链接、重复链接。
        assertError(put(resubmissionPath(expenseId), expenseBody(List.of(), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 400, "INVALID_INPUT");
        assertError(put(resubmissionPath(expenseId),
                expenseBody(List.of(item("   ", "10.00")), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 400, "INVALID_INPUT");
        assertError(put(resubmissionPath(expenseId),
                expenseBody(standardItems(), List.of("   ")), accounts.login(MEMBER_A1_USERNAME)),
                400, "INVALID_INPUT");
        assertError(put(resubmissionPath(expenseId),
                expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE, EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 400, "INVALID_INPUT");

        // 编号不存在或非法同样按不可见处理。
        assertError(put(resubmissionPath(9_999_999L), expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 404, "EXPENSE_NOT_FOUND");
        assertError(put("/api/v1/expenses/abc/resubmission", expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE)),
                accounts.login(MEMBER_A1_USERNAME)), 404, "EXPENSE_NOT_FOUND");

        // 每例之后登记仍待修改，原明细与凭证未被替换，实际费用与原因保持原值：无部分写入。
        assertThat(expenseStatus(expenseId)).isEqualTo("PENDING_REVISION");
        assertThat(expenseItemCount(expenseId)).isEqualTo(2);
        assertThat(expenseEvidenceUrls(expenseId)).containsExactly(EVIDENCE_URL_ONE, EVIDENCE_URL_TWO);
        assertThat(expenseColumnAsNumber(expenseId, "actual_amount")).isEqualByComparingTo(ACTUAL_AMOUNT);
        assertThat(expenseColumn(expenseId, "return_reason")).isEqualTo(RETURN_REASON);
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(budgetTransactionsOf(applicationId)).hasSize(2);

        // 合法重提即可成功，证明拒绝只与入参有关。
        assertThat(put(resubmissionPath(expenseId), expenseBody(standardItems(), List.of(RESUBMITTED_EVIDENCE_URL)),
                accounts.login(MEMBER_A1_USERNAME)).statusCode()).isEqualTo(200);
        assertThat(expenseStatus(expenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
    }

    // ---- 夹具 ----

    private List<Map<String, String>> standardItems() {
        return List.of(item(COMPUTE_ITEM_NAME, COMPUTE_ITEM_AMOUNT), item(STORAGE_ITEM_NAME, STORAGE_ITEM_AMOUNT));
    }

    /** 提交并批准一笔申请，返回已批准的申请编号。 */
    private long approvedApplication() throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("projectId", String.valueOf(projectA1Id));
        body.put("offerId", String.valueOf(offerId));
        body.put("requestedAmount", APPROVED_AMOUNT);
        body.put("rentalDurationHours", RENTAL_DURATION_HOURS);
        HttpResponse<String> submission = post("/api/v1/teams/" + teamAId + "/applications",
                objectMapper.writeValueAsString(body), accounts.login(MEMBER_A1_USERNAME));
        assertThat(submission.statusCode()).as("夹具提交应成功返回 201，实得 %s", submission.body()).isEqualTo(201);
        long applicationId = dataOf(submission).path("applicationId").asLong();

        HttpResponse<String> approval = post("/api/v1/applications/" + applicationId + "/decisions",
                decisionBody("APPROVE"), accounts.login(OWNER_A_USERNAME));
        assertThat(approval.statusCode()).as("夹具批准应成功，实得 %s", approval.body()).isEqualTo(200);
        assertThat(applicationStatus(applicationId)).isEqualTo("APPROVED");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        return applicationId;
    }

    /** 以成员身份提交费用登记，返回费用登记编号。 */
    private long submittedExpense(long applicationId) throws Exception {
        HttpResponse<String> response = post("/api/v1/applications/" + applicationId + "/expense",
                expenseBody(standardItems(), List.of(EVIDENCE_URL_ONE, EVIDENCE_URL_TWO)),
                accounts.login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("夹具登记应成功返回 201，实得 %s", response.body()).isEqualTo(201);
        return dataOf(response).path("expenseId").asLong();
    }

    private HttpResponse<String> returnExpense(long expenseId, String reason) throws Exception {
        return post(returnPath(expenseId), returnBody(reason), accounts.login(OWNER_A_USERNAME));
    }

    private Map<String, String> item(String name, String amount) {
        Map<String, String> item = new HashMap<>();
        item.put("name", name);
        item.put("amount", amount);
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

    private String returnBody(String reason) throws Exception {
        Map<String, String> body = new HashMap<>();
        if (reason != null) {
            body.put("reason", reason);
        }
        return objectMapper.writeValueAsString(body);
    }

    private String confirmationBody(String operationNumber) throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("operationNumber", operationNumber);
        return objectMapper.writeValueAsString(body);
    }

    private String decisionBody(String action) throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("action", action);
        return objectMapper.writeValueAsString(body);
    }

    private String returnPath(long expenseId) {
        return "/api/v1/expenses/" + expenseId + "/return";
    }

    private String resubmissionPath(long expenseId) {
        return "/api/v1/expenses/" + expenseId + "/resubmission";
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

    /** 写入一条按卡计费的完整报价，预计总费用 0.50 × 1 卡 × 100 小时 + 20.00 + 10.00 = 80.00。 */
    private long insertOfferWithQuote() {
        int seq = ++offerSequence;
        String platformSource = "https://expense-return-platform.example/seq-" + seq;
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('费用退回平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/expense-return-a100-" + seq;
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://expense-return-platform.example/a100-1-" + seq;
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 1, '8 vCPU / 32GB', ?, 'https://expense-return-platform.example/a100-1/order',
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
                VALUES (?, ?, 'CNY', 'PER_GPU_HOUR', ?, ?, 1.0000, ?, ?, ?)
                """, offer, offerSource + "/quote", new BigDecimal(UNIT_PRICE), new BigDecimal(FIXED_FEE),
                new BigDecimal(MANDATORY_FEE), Timestamp.valueOf(verifiedAt), Timestamp.valueOf(expiresAt));
        return offer;
    }

    // ---- 数据库断言 ----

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

    private String applicationStatus(long applicationId) {
        return jdbcTemplate.queryForObject("SELECT status FROM compute_application WHERE id = ?",
                String.class, applicationId);
    }

    private String expenseStatus(long expenseId) {
        return jdbcTemplate.queryForObject("SELECT status FROM expense WHERE id = ?", String.class, expenseId);
    }

    private String expenseColumn(long expenseId, String column) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM expense WHERE id = ?",
                String.class, expenseId);
    }

    private BigDecimal expenseColumnAsNumber(long expenseId, String column) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM expense WHERE id = ?",
                BigDecimal.class, expenseId);
    }

    private Long expenseColumnAsLong(long expenseId, String column) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM expense WHERE id = ?",
                Long.class, expenseId);
    }

    private int expenseItemCount(long expenseId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM expense_item WHERE expense_id = ?", Integer.class, expenseId);
        return count == null ? 0 : count;
    }

    private int expenseEvidenceCount(long expenseId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM expense_evidence WHERE expense_id = ?", Integer.class, expenseId);
        return count == null ? 0 : count;
    }

    private List<String> expenseEvidenceUrls(long expenseId) {
        return jdbcTemplate.queryForList(
                "SELECT evidence_url FROM expense_evidence WHERE expense_id = ? ORDER BY id",
                String.class, expenseId);
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    // ---- HTTP ----

    private HttpResponse<String> post(String path, String jsonBody, String sessionId) throws Exception {
        return send("POST", path, jsonBody, sessionId);
    }

    private HttpResponse<String> put(String path, String jsonBody, String sessionId) throws Exception {
        return send("PUT", path, jsonBody, sessionId);
    }

    private HttpResponse<String> send(String method, String path, String jsonBody, String sessionId)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(accounts.url(path)))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(jsonBody));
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
