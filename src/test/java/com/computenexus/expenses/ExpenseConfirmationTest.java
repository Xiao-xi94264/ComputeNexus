package com.computenexus.expenses;

import com.computenexus.support.AccountSessionFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 04 票验收：负责人确认费用时在同一事务内结算团队与项目预算。
 *
 * <p>真实内嵌容器 + 真实 H2 + Flyway 迁移，全部走 HTTP：真实登录、经提交入口建申请、
 * 经决策入口批准 100.00、经登记入口提交合计 75.00 的费用与凭证，再经本票的确认入口结算，
 * 最后经 06 票的流水查询入口核对两级流水。失败用例同时核对申请与费用登记状态、
 * 两级预算与流水均无部分写入。
 *
 * <p>确认金额取登记的实际费用，释放差额等于批准额度减去确认金额：批准 100.00、确认 75.00、
 * 释放 25.00（规格第 5 节、规格复核清单「主流程演示」）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExpenseConfirmationTest {

    private static final String OWNER_A_USERNAME = "exp-conf-owner-a";

    private static final String MEMBER_A1_USERNAME = "exp-conf-member-a1";

    private static final String MEMBER_A2_USERNAME = "exp-conf-member-a2";

    private static final String OWNER_B_USERNAME = "exp-conf-owner-b";

    private static final String UNJOINED_USERNAME = "exp-conf-unjoined";

    private static final String TEAM_A_NAME = "费用确认团队A";

    private static final String TEAM_B_NAME = "费用确认团队B";

    private static final String PROJECT_A1_NAME = "费用确认项目A1";

    /** 申请与批准金额：两级占用都等于该值。 */
    private static final String APPROVED_AMOUNT = "100.00";

    private static final String RENTAL_DURATION_HOURS = "100";

    private static final String UNIT_PRICE = "0.50";

    private static final String FIXED_FEE = "20.00";

    private static final String MANDATORY_FEE = "10.00";

    private static final String TEAM_TOTAL_BUDGET = "1000.00";

    private static final String PROJECT_LIMIT = "500.00";

    /** 实际费用合计：低于批准额度，释放 25.00。 */
    private static final String COMPUTE_ITEM_AMOUNT = "50.00";

    private static final String STORAGE_ITEM_AMOUNT = "25.00";

    private static final String ACTUAL_AMOUNT = "75.00";

    private static final String RELEASED_AMOUNT = "25.00";

    private static final String CONFIRMATION_OPERATION = "confirmation-04-0001";

    private static final String EVIDENCE_URL_ONE = "https://billing.example/expense-04-1.png";

    private static final String EVIDENCE_URL_TWO = "https://billing.example/expense-04-2.pdf";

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
        // 子表先删：流水引用费用登记，费用明细与凭证引用费用登记，费用登记引用算力申请。
        jdbcTemplate.update("DELETE FROM budget_transaction");
        jdbcTemplate.update("DELETE FROM expense_correction");
        jdbcTemplate.update("DELETE FROM expense_item");
        jdbcTemplate.update("DELETE FROM expense_evidence");
        jdbcTemplate.update("DELETE FROM expense");
        jdbcTemplate.update("DELETE FROM approval_record");
        jdbcTemplate.update("DELETE FROM application_change");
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
    void ownerReducesSettledExpenseAndReleasesBothBudgets() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        String owner = accounts.login(OWNER_A_USERNAME);
        assertThat(confirm(expenseId, CONFIRMATION_OPERATION, owner).statusCode()).isEqualTo(200);

        HttpResponse<String> response = correct(expenseId, "correction-07-decrease", "60.00", "账单减免", owner);
        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode correction = dataOf(response);
        assertThat(correction.path("originalConfirmedAmount").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(correction.path("amountBefore").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(correction.path("amountAfter").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(correction.path("difference").decimalValue()).isEqualByComparingTo("-15.00");
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("60.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("60.00");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(6);
        assertThat(expenseStatus(expenseId)).isEqualTo("SETTLED");
        assertThat(applicationStatus(applicationId)).isEqualTo("SETTLED");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsIncreaseWhenEitherBudgetHasInsufficientRemainingAmount(boolean teamLimited) throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        String owner = accounts.login(OWNER_A_USERNAME);
        HttpResponse<String> settlement = confirm(expenseId, CONFIRMATION_OPERATION, owner);
        assertThat(settlement.statusCode()).isEqualTo(200);

        long otherApplicationId = approvedApplication();
        assertThat(otherApplicationId).isNotEqualTo(applicationId);
        if (teamLimited) {
            jdbcTemplate.update("UPDATE team_budget SET total_budget = 189.99 WHERE team_id = ?", teamAId);
        } else {
            jdbcTemplate.update("UPDATE project_budget SET project_limit = 189.99 WHERE project_id = ?", projectA1Id);
        }

        List<Map<String, Object>> originalTransactions = budgetTransactionsOf(applicationId);
        HttpResponse<String> response = correct(expenseId, "correction-07-increase", "90.00", "补录账单", owner);
        assertError(response, 409, "INSUFFICIENT_BUDGET");
        assertThat(objectMapper.readTree(response.body()).path("message").asText())
                .contains(teamLimited ? "团队" : "项目");
        assertThat(expenseCorrectionCount(expenseId)).isZero();
        assertThat(budgetTransactionsOf(applicationId)).isEqualTo(originalTransactions);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("75.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("75.00");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("100.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("100.00");
        assertThat(expenseStatus(expenseId)).isEqualTo("SETTLED");
        assertThat(applicationStatus(applicationId)).isEqualTo("SETTLED");
        assertThat(dataOf(confirm(expenseId, CONFIRMATION_OPERATION, owner))).isEqualTo(dataOf(settlement));
    }

    @Test
    void increaseUsesCurrentAmountAndExposesHistoryAndConfirmedSpending() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        String owner = accounts.login(OWNER_A_USERNAME);
        HttpResponse<String> settlement = confirm(expenseId, CONFIRMATION_OPERATION, owner);
        assertThat(settlement.statusCode()).isEqualTo(200);
        HttpResponse<String> decrease = correct(expenseId, "correction-07-down", "60.00", "账单减免", owner);
        assertThat(decrease.statusCode()).isEqualTo(201);

        HttpResponse<String> increase = correct(expenseId, "correction-07-up", "110.00", "补录账单", owner);
        assertThat(increase.statusCode()).isEqualTo(201);
        JsonNode correction = dataOf(increase);
        assertThat(correction.path("originalConfirmedAmount").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(correction.path("amountBefore").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(correction.path("amountAfter").decimalValue()).isEqualByComparingTo("110.00");
        assertThat(correction.path("difference").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(correction.path("reason").asText()).isEqualTo("补录账单");
        assertThat(correction.path("confirmedByAccountId").asLong()).isEqualTo(ownerAId);

        JsonNode detail = dataOf(get("/api/v1/applications/" + applicationId + "/expense", owner));
        assertThat(detail.path("actualAmount").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(detail.path("originalConfirmedAmount").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(detail.path("currentAmount").decimalValue()).isEqualByComparingTo("110.00");
        assertThat(detail.path("corrections")).hasSize(2);
        assertThat(detail.path("corrections").get(0).path("correctionId"))
                .isEqualTo(dataOf(decrease).path("correctionId"));
        assertThat(detail.path("corrections").get(1).path("correctionId"))
                .isEqualTo(correction.path("correctionId"));
        assertThat(detail.path("status").asText()).isEqualTo("SETTLED");
        assertThat(applicationStatus(applicationId)).isEqualTo("SETTLED");

        BigDecimal storedCurrentAmount = jdbcTemplate.queryForObject("""
                SELECT actual_amount + (SELECT SUM(difference) FROM expense_correction WHERE expense_id = expense.id)
                FROM expense WHERE id = ?
                """, BigDecimal.class, expenseId);
        assertThat(storedCurrentAmount).isEqualByComparingTo("110.00")
                .isEqualByComparingTo(detail.path("currentAmount").decimalValue());
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("110.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("110.00");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");

        assertCorrectionTransactions(applicationId, owner, dataOf(decrease), "75.00", "60.00");
        assertCorrectionTransactions(applicationId, owner, correction, "60.00", "110.00");
        assertThat(expenseColumn(expenseId, "operation_no")).isEqualTo(CONFIRMATION_OPERATION);
        List<Map<String, Object>> transactionsBeforeReplay = budgetTransactionsOf(applicationId);
        assertThat(transactionsBeforeReplay).hasSize(8);
        HttpResponse<String> replay = confirm(expenseId, CONFIRMATION_OPERATION, owner);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(dataOf(replay)).isEqualTo(dataOf(settlement));
        assertThat(dataOf(get("/api/v1/applications/" + applicationId + "/expense", owner))).isEqualTo(detail);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("110.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("110.00");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(budgetTransactionsOf(applicationId)).isEqualTo(transactionsBeforeReplay);
    }

    private void assertCorrectionTransactions(long applicationId, String owner, JsonNode correction,
                                              String before, String after) throws Exception {
        long correctionId = correction.path("correctionId").asLong();
        String operation = correction.path("operationNumber").asText();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT budget_object, amount_before, amount_after FROM budget_transaction
                WHERE expense_correction_id = ? AND operation_no = ? AND change_type = 'CORRECTION'
                ORDER BY id
                """, correctionId, operation);
        assertThat(rows).extracting(row -> row.get("BUDGET_OBJECT")).containsExactly("TEAM", "PROJECT");
        for (Map<String, Object> row : rows) {
            assertThat((BigDecimal) row.get("AMOUNT_BEFORE")).isEqualByComparingTo(before);
            assertThat((BigDecimal) row.get("AMOUNT_AFTER")).isEqualByComparingTo(after);
        }
        JsonNode page = dataOf(get("/api/v1/teams/" + teamAId + "/budget-transactions?computeApplicationId="
                + applicationId, owner));
        int correctionRows = 0;
        for (JsonNode row : page.path("items")) {
            if (operation.equals(row.path("operationNumber").asText())) {
                assertThat(row.path("expenseCorrectionId").asLong()).isEqualTo(correctionId);
                correctionRows++;
            }
        }
        assertThat(correctionRows).isEqualTo(2);
    }

    @Test
    void repeatsOriginalCorrectionAfterLaterChangeAndRejectsDifferentContent() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        String owner = accounts.login(OWNER_A_USERNAME);
        assertThat(confirm(expenseId, CONFIRMATION_OPERATION, owner).statusCode()).isEqualTo(200);

        String firstOperation = "correction-07-original";
        HttpResponse<String> first = correct(expenseId, firstOperation, "60.00", "账单减免", owner);
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(correct(expenseId, "correction-07-later", "90.00", "补录账单", owner).statusCode()).isEqualTo(201);

        HttpResponse<String> replay = correct(expenseId, firstOperation, "60.00", "账单减免", owner);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(dataOf(replay)).isEqualTo(dataOf(first));
        assertError(correct(expenseId, firstOperation, "55.00", "账单减免", owner), 409, "OPERATION_CONFLICT");
        assertError(correct(expenseId, firstOperation, "60.00", "另一个原因", owner), 409, "OPERATION_CONFLICT");
        assertError(correct(expenseId, firstOperation, "0.00", "账单减免", owner), 409, "OPERATION_CONFLICT");
        assertError(correct(expenseId, firstOperation, "60.00", " ", owner), 409, "OPERATION_CONFLICT");
        assertError(correct(expenseId, firstOperation, "60.00", " 账单减免 ", owner), 409, "OPERATION_CONFLICT");
        assertThat(expenseCorrectionCount(expenseId)).isEqualTo(2);
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(8);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("90.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("90.00");
    }

    @Test
    void conflictingSettlementOperationRollsBackCorrectionAndBothBudgetUpdates() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        String owner = accounts.login(OWNER_A_USERNAME);
        HttpResponse<String> settlement = confirm(expenseId, CONFIRMATION_OPERATION, owner);
        assertThat(settlement.statusCode()).isEqualTo(200);
        List<Map<String, Object>> originalTransactions = budgetTransactionsOf(applicationId);

        assertError(correct(expenseId, CONFIRMATION_OPERATION, "60.00", "账单减免", owner),
                409, "OPERATION_CONFLICT");
        assertThat(expenseCorrectionCount(expenseId)).isZero();
        assertThat(budgetTransactionsOf(applicationId)).isEqualTo(originalTransactions);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("75.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("75.00");
        assertThat(dataOf(confirm(expenseId, CONFIRMATION_OPERATION, owner))).isEqualTo(dataOf(settlement));
    }

    @Test
    void correctionRequiresSettledExpenseOwnerAndValidInput() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        String owner = accounts.login(OWNER_A_USERNAME);
        String operation = "correction-07-validation";
        assertError(correct(expenseId, operation, "60.00", "账单减免", owner), 409, "INVALID_TRANSITION");
        assertThat(confirm(expenseId, CONFIRMATION_OPERATION, owner).statusCode()).isEqualTo(200);

        assertError(correct(expenseId, operation, "60.00", "账单减免", null), 401, "AUTH_REQUIRED");
        assertError(correct(expenseId, operation, "60.00", "账单减免", accounts.login(MEMBER_A1_USERNAME)),
                403, "FORBIDDEN");
        assertError(correct(expenseId, operation, "60.00", "账单减免", accounts.login(OWNER_B_USERNAME)),
                404, "EXPENSE_NOT_FOUND");
        assertError(correct(expenseId, " ", "60.00", "账单减免", owner), 422, "INVALID_INPUT");
        assertError(correct(expenseId, operation, "60.00", " ", owner), 422, "INVALID_INPUT");
        assertError(post("/api/v1/expenses/" + expenseId + "/corrections",
                """
                {"operationNumber":"wrong-shape","correctedAmount":"60.00","reason":[]}
                """, owner), 422, "INVALID_INPUT");
        for (String amount : List.of("75.00", "0.00", "-1.00", "60.001", "10000000000.00")) {
            assertError(correct(expenseId, operation, amount, "账单减免", owner), 422, "INVALID_AMOUNT");
        }
        assertThat(expenseCorrectionCount(expenseId)).isZero();
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(4);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("75.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("75.00");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentBudgetLimitChangeChecksLatestConfirmedSpending(boolean teamLimit) throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        String owner = accounts.login(OWNER_A_USERNAME);
        assertThat(confirm(expenseId, CONFIRMATION_OPERATION, owner).statusCode()).isEqualTo(200);
        String budgetPath = "/api/v1/teams/" + teamAId
                + (teamLimit ? "/budget" : "/projects/" + projectA1Id + "/budget");
        String requestBody = objectMapper.writeValueAsString(
                Map.of(teamLimit ? "totalBudget" : "projectLimit", "90.00"));
        HttpRequest configure = HttpRequest.newBuilder(URI.create(accounts.url(budgetPath)))
                .header("Content-Type", "application/json")
                .header("Cookie", "JSESSIONID=" + owner)
                .PUT(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();

        var worker = Executors.newSingleThreadExecutor();
        try {
            Future<HttpResponse<String>> configuration;
            try (var connection = jdbcTemplate.getDataSource().getConnection()) {
                connection.setAutoCommit(false);
                // 模拟一笔结算后的支出增额已写入两级预算，事务尚未提交。
                try (var teamUpdate = connection.prepareStatement(
                        "UPDATE team_budget SET confirmed_expense = 110.00 WHERE team_id = ?");
                     var projectUpdate = connection.prepareStatement(
                             "UPDATE project_budget SET confirmed_expense = 110.00 WHERE project_id = ?")) {
                    teamUpdate.setLong(1, teamAId);
                    teamUpdate.executeUpdate();
                    projectUpdate.setLong(1, projectA1Id);
                    projectUpdate.executeUpdate();
                }
                configuration = worker.submit(() -> httpClient.send(configure, HttpResponse.BodyHandlers.ofString()));
                await().pollInterval(10, TimeUnit.MILLISECONDS).atMost(2, TimeUnit.SECONDS).until(() ->
                        jdbcTemplate.queryForObject(
                                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL",
                                Integer.class) == 1);
                connection.commit();
            }
            assertError(configuration.get(5, TimeUnit.SECONDS), 409, "BUDGET_LIMIT_TOO_LOW");
        } finally {
            worker.shutdownNow();
        }
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("110.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("110.00");
    }

    private long expenseCorrectionCount(long expenseId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM expense_correction WHERE expense_id = ?",
                Long.class, expenseId);
    }

    private HttpResponse<String> correct(long expenseId, String operation, String amount, String reason,
                                         String sessionId) throws Exception {
        return post("/api/v1/expenses/" + expenseId + "/corrections", objectMapper.writeValueAsString(Map.of(
                "operationNumber", operation, "correctedAmount", amount, "reason", reason)), sessionId);
    }

    @Test
    void ownerConfirmsExpenseAndSettlesBothBudgets() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE,
                EVIDENCE_URL_TWO));

        HttpResponse<String> response = confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME));
        assertThat(response.statusCode()).as("确认应成功，实得 %s", response.body()).isEqualTo(200);
        JsonNode data = dataOf(response);

        // 返回确认金额、释放差额与本次结算的操作编号。
        assertThat(data.path("expenseId").asLong()).isEqualTo(expenseId);
        assertThat(data.path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(data.path("status").asText()).isEqualTo("SETTLED");
        assertThat(data.path("confirmedAmount").decimalValue()).isEqualByComparingTo(ACTUAL_AMOUNT);
        assertThat(data.path("releasedAmount").decimalValue()).isEqualByComparingTo(RELEASED_AMOUNT);
        assertThat(data.path("operationNumber").asText()).isEqualTo(CONFIRMATION_OPERATION);

        // 流水关联：团队与项目各一行、同一操作编号、变动前为原占用、变动后占用清零。
        JsonNode transactions = data.path("budgetTransactions");
        assertThat(transactions).hasSize(2);
        for (JsonNode transaction : transactions) {
            assertThat(transaction.path("operationNumber").asText()).isEqualTo(CONFIRMATION_OPERATION);
            assertThat(transaction.path("changeType").asText()).isEqualTo("SETTLE");
            assertThat(transaction.path("computeApplicationId").asLong()).isEqualTo(applicationId);
            assertThat(transaction.path("expenseId").asLong()).isEqualTo(expenseId);
            assertThat(transaction.path("amountBefore").decimalValue()).isEqualByComparingTo(APPROVED_AMOUNT);
            assertThat(transaction.path("amountAfter").decimalValue()).isEqualByComparingTo("0.00");
        }
        assertThat(transactions.get(0).path("budgetObject").asText()).isEqualTo("TEAM");
        assertThat(transactions.get(1).path("budgetObject").asText()).isEqualTo("PROJECT");

        // 费用登记与算力申请同时到达已结算，确认人与操作编号落库。
        assertThat(expenseStatus(expenseId)).isEqualTo("SETTLED");
        assertThat(expenseColumnAsNumber(expenseId, "confirmed_by_account_id")).isEqualTo(ownerAId);
        assertThat(expenseColumn(expenseId, "operation_no")).isEqualTo(CONFIRMATION_OPERATION);
        assertThat(expenseColumn(expenseId, "confirmed_at")).isNotNull();
        assertThat(applicationStatus(applicationId)).isEqualTo("SETTLED");
        assertThat(applicationApprovedAmount(applicationId)).isEqualByComparingTo(APPROVED_AMOUNT);

        // 两级预算：占用清零、已确认支出等于确认金额，审批时的占用被撤销。
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(teamConfirmedExpense()).isEqualByComparingTo(ACTUAL_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo(ACTUAL_AMOUNT);

        // 预算查询入口同源：可用预算与项目剩余额度扣除已确认支出、不再被占用。
        JsonNode teamBudget = dataOf(get("/api/v1/teams/" + teamAId + "/budget",
                accounts.login(OWNER_A_USERNAME)));
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(teamBudget.path("confirmedExpense").decimalValue()).isEqualByComparingTo(ACTUAL_AMOUNT);
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("925.00");
        JsonNode projectBudget = dataOf(get("/api/v1/teams/" + teamAId + "/projects/" + projectA1Id + "/budget",
                accounts.login(OWNER_A_USERNAME)));
        assertThat(projectBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(projectBudget.path("confirmedExpense").decimalValue()).isEqualByComparingTo(ACTUAL_AMOUNT);
        assertThat(projectBudget.path("remainingLimit").decimalValue()).isEqualByComparingTo("425.00");
    }

    @Test
    void settlementIsVisibleThroughTeamBudgetTransactions() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        HttpResponse<String> response = confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME));
        assertThat(response.statusCode()).isEqualTo(200);

        // 06 票入口按算力申请回查：审批占用 2 条 + 本次结算 2 条。
        JsonNode page = dataOf(get("/api/v1/teams/" + teamAId + "/budget-transactions?computeApplicationId="
                + applicationId, accounts.login(OWNER_A_USERNAME)));
        assertThat(page.path("totalItems").asLong()).isEqualTo(4L);
        JsonNode items = page.path("items");
        assertThat(items).hasSize(4);

        int settleRows = 0;
        int occupyRows = 0;
        for (JsonNode item : items) {
            assertThat(item.path("computeApplicationId").asLong()).isEqualTo(applicationId);
            assertThat(item.path("teamId").asLong()).isEqualTo(teamAId);
            assertThat(item.path("projectId").asLong()).isEqualTo(projectA1Id);
            if ("SETTLE".equals(item.path("changeType").asText())) {
                settleRows++;
                // 同一操作编号关联团队与项目两级结算，占用从批准额度降到零。
                assertThat(item.path("operationNumber").asText()).isEqualTo(CONFIRMATION_OPERATION);
                assertThat(item.path("expenseId").asLong()).isEqualTo(expenseId);
                assertThat(item.path("amountBefore").decimalValue()).isEqualByComparingTo(APPROVED_AMOUNT);
                assertThat(item.path("amountAfter").decimalValue()).isEqualByComparingTo("0.00");
            } else {
                occupyRows++;
                assertThat(item.path("changeType").asText()).isEqualTo("OCCUPY");
                assertThat(item.path("amountBefore").decimalValue()).isEqualByComparingTo("0.00");
                assertThat(item.path("amountAfter").decimalValue()).isEqualByComparingTo(APPROVED_AMOUNT);
            }
        }
        assertThat(settleRows).isEqualTo(2);
        assertThat(occupyRows).isEqualTo(2);

        // 占用减少 100.00、已确认支出增加 75.00，二者之差即释放差额 25.00。
        assertThat(new BigDecimal(APPROVED_AMOUNT).subtract(teamConfirmedExpense()))
                .isEqualByComparingTo(RELEASED_AMOUNT);
    }

    @Test
    void confirmationWithoutEvidenceIsRejectedWithoutPartialWrite() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of());

        // 规格第 5 节：确认时至少有 1 份有效凭证；无凭证按 422 INVALID_EVIDENCE 拒绝。
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME)),
                422, "INVALID_EVIDENCE");
        assertNothingSettled(applicationId, expenseId);

        // 凭证链接被改成空白同样不算有效凭证。
        submittedEvidenceIds(expenseId).forEach(id -> jdbcTemplate.update(
                "UPDATE expense_evidence SET evidence_url = '   ' WHERE id = ?", id));
        jdbcTemplate.update("INSERT INTO expense_evidence (expense_id, evidence_url, recorded_at) VALUES (?, '  ', ?)",
                expenseId, Timestamp.valueOf(LocalDateTime.now()));
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME)),
                422, "INVALID_EVIDENCE");
        assertNothingSettled(applicationId, expenseId);
    }

    @Test
    void approvedSupplementCoversOverrunAndIsOccupiedOnlyOnce() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, List.of(item("算力费用", "120.00")),
                List.of(EVIDENCE_URL_ONE));
        String owner = accounts.login(OWNER_A_USERNAME);
        assertSupplementRequired(applicationId, expenseId, owner, APPROVED_AMOUNT);

        String decisionPath = submitSupplement(applicationId, "20.00");
        assertSupplementRequired(applicationId, expenseId, owner, APPROVED_AMOUNT);
        dataOf(post(decisionPath, decisionBody("APPROVE"), owner));
        assertThat(applicationApprovedAmount(applicationId)).isEqualByComparingTo("120.00");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("120.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("120.00");

        HttpResponse<String> result = confirm(expenseId, CONFIRMATION_OPERATION, owner);
        assertThat(result.statusCode()).isEqualTo(200);
        JsonNode settlement = dataOf(result);
        assertThat(settlement.path("confirmedAmount").decimalValue()).isEqualByComparingTo("120.00");
        assertThat(settlement.required("releasedAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(applicationStatus(applicationId)).isEqualTo("SETTLED");
        assertThat(expenseStatus(expenseId)).isEqualTo("SETTLED");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("120.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("120.00");

        for (String object : List.of("TEAM", "PROJECT")) {
            assertThat(jdbcTemplate.query("""
                    SELECT change_type, amount_before, amount_after
                    FROM budget_transaction WHERE compute_application_id = ? AND budget_object = ?
                    ORDER BY id
                    """, (rs, row) -> rs.getString(1) + " " + rs.getBigDecimal(2) + " -> " + rs.getBigDecimal(3),
                    applicationId, object)).containsExactly(
                    "OCCUPY 0.00 -> 100.00", "OCCUPY 100.00 -> 120.00", "SETTLE 120.00 -> 0.00");
        }
    }

    private String submitSupplement(long applicationId, String amount) throws Exception {
        String path = "/api/v1/applications/" + applicationId + "/changes";
        String body = objectMapper.writeValueAsString(Map.of("changeType", "SUPPLEMENTAL_BUDGET",
                "supplementalAmount", amount, "reason", "租期延长"));
        JsonNode change = dataOf(post(path, body, accounts.login(MEMBER_A1_USERNAME)));
        assertThat(change.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        return path + "/" + change.required("changeId").asLong() + "/decisions";
    }

    private void assertSupplementRequired(long applicationId, long expenseId, String owner,
                                          String approvedTotal) throws Exception {
        var before = budgetTransactionsOf(applicationId);
        HttpResponse<String> response = confirm(expenseId, CONFIRMATION_OPERATION, owner);
        assertError(response, 409, "SUPPLEMENT_REQUIRED");
        assertThat(objectMapper.readTree(response.body()).path("message").asText())
                .contains("PENDING_EXPENSE_CONFIRMATION");
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(expenseStatus(expenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(applicationApprovedAmount(applicationId)).isEqualByComparingTo(approvedTotal);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(approvedTotal);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(approvedTotal);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("0.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("0.00");
        assertThat(expenseColumn(expenseId, "operation_no")).isNull();
        assertThat(budgetTransactionsOf(applicationId)).isEqualTo(before);
    }

    @Test
    void settlementQueuedBehindApprovalReleasesTheUpdatedOccupation() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        String decisionPath = submitSupplement(applicationId, "20.00");
        String owner = accounts.login(OWNER_A_USERNAME);

        // 用项目锁暂停已持有团队锁的追加审批，让确认排在审批之后，避免靠休眠猜测顺序。
        var workers = Executors.newFixedThreadPool(2);
        try {
            Future<HttpResponse<String>> approval;
            Future<HttpResponse<String>> confirmation;
            try (var connection = jdbcTemplate.getDataSource().getConnection()) {
                connection.setAutoCommit(false);
                try (var statement = connection.prepareStatement(
                        "SELECT id FROM project_budget WHERE project_id = ? FOR UPDATE")) {
                    statement.setLong(1, projectA1Id);
                    statement.executeQuery().close();
                }
                approval = workers.submit(() -> post(decisionPath, decisionBody("APPROVE"), owner));
                awaitBlockedRequests(1);
                confirmation = workers.submit(() -> confirm(expenseId, CONFIRMATION_OPERATION, owner));
                awaitBlockedRequests(2);
                connection.commit();
            }

            dataOf(approval.get(5, TimeUnit.SECONDS));
            JsonNode settled = dataOf(confirmation.get(5, TimeUnit.SECONDS));
            assertThat(settled.required("releasedAmount").decimalValue()).isEqualByComparingTo("45.00");
            assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
            assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");
            assertThat(teamConfirmedExpense()).isEqualByComparingTo(ACTUAL_AMOUNT);
            assertThat(projectConfirmedExpense()).isEqualByComparingTo(ACTUAL_AMOUNT);
        } finally {
            workers.shutdownNow();
        }
    }

    private void awaitBlockedRequests(int count) {
        await().pollInterval(10, TimeUnit.MILLISECONDS).atMost(2, TimeUnit.SECONDS).until(() ->
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL",
                        Integer.class) == count);
    }

    @ParameterizedTest
    @CsvSource({
            "REJECT, REJECTED, 20.00, 100.00",
            "CANCEL, CANCELLED, 20.00, 100.00",
            "APPROVE, APPROVED, 19.99, 119.99"
    })
    void insufficientSupplementDoesNotAllowSettlement(String action, String status, String amount,
                                                     String approvedTotal) throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, List.of(item("算力费用", "120.00")),
                List.of(EVIDENCE_URL_ONE));
        String path = submitSupplement(applicationId, amount);
        String owner = accounts.login(OWNER_A_USERNAME);
        String actor = action.equals("CANCEL") ? accounts.login(MEMBER_A1_USERNAME) : owner;
        String body = objectMapper.writeValueAsString(Map.of("action", action, "reason", "核对追加金额"));
        assertThat(dataOf(post(path, body, actor)).path("change").path("status").asText()).isEqualTo(status);

        assertSupplementRequired(applicationId, expenseId, owner, approvedTotal);
    }

    @Test
    void expenseAboveApprovedAmountRequiresSupplement() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId,
                List.of(item("算力费用", "120.00"), item("存储费用", "5.00")), List.of(EVIDENCE_URL_ONE));

        // 超出批准额度 100.00：返回 SUPPLEMENT_REQUIRED，申请与登记保持待费用确认、占用不撤销。
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME)),
                409, "SUPPLEMENT_REQUIRED");
        assertNothingSettled(applicationId, expenseId);
        assertThat(expenseColumn(expenseId, "operation_no")).isNull();

        // 追加审批通过后按新增批准额度结算由 05 票承接，本票不改变审批额度；
        // 这里只确认拒绝后额度仍为原值，再次确认按原额度仍被拒绝。
        assertThat(applicationApprovedAmount(applicationId)).isEqualByComparingTo(APPROVED_AMOUNT);
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME)),
                409, "SUPPLEMENT_REQUIRED");
        assertNothingSettled(applicationId, expenseId);
    }

    @Test
    void itemTotalMismatchIsRejectedWithoutPartialWrite() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));

        // 库内明细合计被改为 78.00，与登记的实际费用 75.00 不一致：按状态冲突拒绝，预算不变。
        jdbcTemplate.update("UPDATE expense SET actual_amount = 78.00 WHERE id = ?", expenseId);
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME)),
                409, "INVALID_TRANSITION");
        assertThat(expenseStatus(expenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("0.00");
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(2);
    }

    @Test
    void onlyPendingConfirmationExpenseCanBeConfirmed() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));

        // 待修改：退回后等待重提，不能确认（03 票入口尚未落地，按退回后的库内状态准备）。
        jdbcTemplate.update("UPDATE expense SET status = 'PENDING_REVISION' WHERE id = ?", expenseId);
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME)),
                409, "INVALID_TRANSITION");
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(2);

        // 恢复待费用确认后可正常结算，证明拒绝只与状态有关。
        jdbcTemplate.update("UPDATE expense SET status = 'PENDING_EXPENSE_CONFIRMATION' WHERE id = ?", expenseId);
        assertThat(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME)).statusCode())
                .isEqualTo(200);
    }

    @Test
    void repeatedConfirmationDoesNotSettleTwice() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        String owner = accounts.login(OWNER_A_USERNAME);
        assertNothingSettled(applicationId, expenseId);

        HttpResponse<String> first = confirm(expenseId, CONFIRMATION_OPERATION, owner);
        assertThat(first.statusCode()).isEqualTo(200);
        JsonNode firstData = dataOf(first);
        assertThat(firstData.required("confirmedAmount").decimalValue()).isEqualByComparingTo(ACTUAL_AMOUNT);
        assertThat(firstData.required("releasedAmount").decimalValue()).isEqualByComparingTo(RELEASED_AMOUNT);
        List<Map<String, Object>> transactionsAfterSettlement = budgetTransactionsOf(applicationId);
        assertThat(transactionsAfterSettlement).hasSize(4);
        assertBothBudgetsSettled();
        assertThat(expenseStatus(expenseId)).isEqualTo("SETTLED");
        assertThat(expenseColumn(expenseId, "operation_no")).isEqualTo(CONFIRMATION_OPERATION);
        String confirmedAt = expenseColumn(expenseId, "confirmed_at");
        assertThat(confirmedAt).isNotNull();
        assertThat(jdbcTemplate.queryForObject("SELECT released_amount FROM expense WHERE id = ?",
                BigDecimal.class, expenseId)).isEqualByComparingTo(RELEASED_AMOUNT);

        List<Map<String, Object>> settlementTransactions = transactionsAfterSettlement.stream()
                .filter(transaction -> "SETTLE".equals(transaction.get("change_type")))
                .toList();
        assertThat(settlementTransactions).extracting(row -> row.get("budget_object"))
                .containsExactly("TEAM", "PROJECT");
        assertThat(settlementTransactions).extracting(row -> row.get("expense_id"))
                .containsExactly(expenseId, expenseId);
        assertThat(firstData.required("budgetTransactions"))
                .extracting(transaction -> transaction.required("transactionId").asLong())
                .containsExactlyElementsOf(settlementTransactions.stream()
                        .map(row -> (Long) row.get("id")).toList());

        HttpResponse<String> replay = confirm(expenseId, CONFIRMATION_OPERATION, owner);
        assertThat(replay.statusCode()).as("重放应返回原结果，实得 %s", replay.body()).isEqualTo(200);
        assertThat(dataOf(replay)).isEqualTo(firstData);
        assertThat(budgetTransactionsOf(applicationId)).isEqualTo(transactionsAfterSettlement);
        assertBothBudgetsSettled();
        assertThat(expenseColumn(expenseId, "confirmed_at")).isEqualTo(confirmedAt);

        assertError(confirm(expenseId, CONFIRMATION_OPERATION, null), 401, "AUTH_REQUIRED");
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(MEMBER_A1_USERNAME)),
                403, "FORBIDDEN");
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_B_USERNAME)),
                404, "EXPENSE_NOT_FOUND");
        assertError(confirm(expenseId, "confirmation-04-0002", owner), 409, "INVALID_TRANSITION");
        assertThat(budgetTransactionsOf(applicationId)).isEqualTo(transactionsAfterSettlement);
        assertBothBudgetsSettled();
        assertThat(expenseColumn(expenseId, "operation_no")).isEqualTo(CONFIRMATION_OPERATION);
    }

    @Test
    void concurrentConfirmationWithSameOperationReturnsOneSettlement() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        String owner = accounts.login(OWNER_A_USERNAME);
        assertNothingSettled(applicationId, expenseId);

        var workers = Executors.newFixedThreadPool(2);
        try {
            Future<HttpResponse<String>> requestA;
            Future<HttpResponse<String>> requestB;
            try (var connection = jdbcTemplate.getDataSource().getConnection()) {
                connection.setAutoCommit(false);
                try (var statement = connection.prepareStatement(
                        "SELECT id FROM team_budget WHERE team_id = ? FOR UPDATE")) {
                    statement.setLong(1, teamAId);
                    statement.executeQuery().close();
                }
                // 两个请求都进入结算并等待团队预算锁，再让它们依次继续。
                requestA = workers.submit(() -> confirm(expenseId, CONFIRMATION_OPERATION, owner));
                requestB = workers.submit(() -> confirm(expenseId, CONFIRMATION_OPERATION, owner));
                awaitBlockedRequests(2);
                connection.commit();
            }

            HttpResponse<String> responseA = requestA.get(5, TimeUnit.SECONDS);
            HttpResponse<String> responseB = requestB.get(5, TimeUnit.SECONDS);
            assertThat(responseA.statusCode()).as("并发请求 A 实得 %s", responseA.body()).isEqualTo(200);
            assertThat(responseB.statusCode()).as("并发请求 B 实得 %s", responseB.body()).isEqualTo(200);
            JsonNode settlement = dataOf(responseA);
            assertThat(dataOf(responseB)).isEqualTo(settlement);
            assertThat(settlement.required("confirmedAmount").decimalValue()).isEqualByComparingTo(ACTUAL_AMOUNT);
            assertThat(settlement.required("releasedAmount").decimalValue()).isEqualByComparingTo(RELEASED_AMOUNT);
            assertThat(settlement.required("budgetTransactions")).hasSize(2);

            assertBothBudgetsSettled();
            assertThat(expenseStatus(expenseId)).isEqualTo("SETTLED");
            assertThat(applicationStatus(applicationId)).isEqualTo("SETTLED");
            assertThat(budgetTransactionCount(applicationId)).isEqualTo(4);

            try (var connection = jdbcTemplate.getDataSource().getConnection()) {
                connection.setAutoCommit(false);
                try (var statement = connection.prepareStatement(
                        "SELECT id FROM team_budget WHERE team_id = ? FOR UPDATE")) {
                    statement.setLong(1, teamAId);
                    statement.executeQuery().close();
                }
                requestA = workers.submit(() -> correct(expenseId, "correction-07-concurrent", "60.00", "账单减免", owner));
                requestB = workers.submit(() -> correct(expenseId, "correction-07-concurrent", "60.00", "账单减免", owner));
                awaitBlockedRequests(2);
                connection.commit();
            }

            responseA = requestA.get(5, TimeUnit.SECONDS);
            responseB = requestB.get(5, TimeUnit.SECONDS);
            assertThat(List.of(responseA.statusCode(), responseB.statusCode())).containsExactlyInAnyOrder(201, 200);
            assertThat(dataOf(responseA)).isEqualTo(dataOf(responseB));
            assertThat(expenseCorrectionCount(expenseId)).isEqualTo(1);
            assertThat(teamConfirmedExpense()).isEqualByComparingTo("60.00");
            assertThat(projectConfirmedExpense()).isEqualByComparingTo("60.00");
            assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
            assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");
            assertThat(budgetTransactionCount(applicationId)).isEqualTo(6);
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void operationNumberUsedByAnotherSettlementIsRejected() throws Exception {
        long firstApplicationId = approvedApplication();
        long firstExpenseId = submittedExpense(firstApplicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        assertThat(confirm(firstExpenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME)).statusCode())
                .isEqualTo(200);

        long secondApplicationId = approvedApplication();
        long secondExpenseId = submittedExpense(secondApplicationId, standardItems(), List.of(EVIDENCE_URL_ONE));

        // 同一操作编号已用于另一笔结算：唯一约束兜底，按业务冲突返回 409 而不是 500。
        assertError(confirm(secondExpenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME)),
                409, "INVALID_TRANSITION");
        assertThat(expenseStatus(secondExpenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(applicationStatus(secondApplicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        // 第二笔的占用仍保留，已确认支出只有第一笔。
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo(ACTUAL_AMOUNT);
        assertThat(budgetTransactionCount(secondApplicationId)).isEqualTo(2);

        // 换一个未用过的操作编号即可正常结算，说明拒绝只与撞号有关。
        assertThat(confirm(secondExpenseId, "confirmation-04-0002", accounts.login(OWNER_A_USERNAME)).statusCode())
                .isEqualTo(200);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("150.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("150.00");
    }

    @Test
    void confirmationRequiresTeamOwnerAndVisibleExpense() throws Exception {
        long applicationId = approvedApplication();
        long expenseId = submittedExpense(applicationId, standardItems(), List.of(EVIDENCE_URL_ONE));
        List<Map<String, Object>> transactionsBefore = budgetTransactionsOf(applicationId);

        // 未登录 401；其他团队负责人、无团队身份与同队其他成员按不可见 404；
        // 申请人本人可见但没有确认权，403。
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, null), 401, "AUTH_REQUIRED");
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(OWNER_B_USERNAME)),
                404, "EXPENSE_NOT_FOUND");
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(UNJOINED_USERNAME)),
                404, "EXPENSE_NOT_FOUND");
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(MEMBER_A1_USERNAME)),
                403, "FORBIDDEN");
        assertError(confirm(expenseId, CONFIRMATION_OPERATION, accounts.login(MEMBER_A2_USERNAME)),
                404, "EXPENSE_NOT_FOUND");

        // 编号不存在或非法同样按不可见处理。
        assertError(confirm(9_999_999L, CONFIRMATION_OPERATION, accounts.login(OWNER_A_USERNAME)),
                404, "EXPENSE_NOT_FOUND");
        assertError(post("/api/v1/expenses/abc/confirmation", confirmationBody(CONFIRMATION_OPERATION),
                accounts.login(OWNER_A_USERNAME)), 404, "EXPENSE_NOT_FOUND");

        // 操作编号缺失：结构性输入问题按 400 拒绝，预算不变。
        assertError(confirm(expenseId, null, accounts.login(OWNER_A_USERNAME)), 400, "INVALID_INPUT");
        assertError(confirm(expenseId, "   ", accounts.login(OWNER_A_USERNAME)), 400, "INVALID_INPUT");

        assertNothingSettled(applicationId, expenseId);
        assertThat(budgetTransactionsOf(applicationId)).isEqualTo(transactionsBefore);
    }

    // ---- 夹具 ----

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
    private long submittedExpense(long applicationId, List<Map<String, String>> items, List<String> evidenceUrls)
            throws Exception {
        HttpResponse<String> response = post("/api/v1/applications/" + applicationId + "/expense",
                expenseBody(items, evidenceUrls), accounts.login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("夹具登记应成功返回 201，实得 %s", response.body()).isEqualTo(201);
        return dataOf(response).path("expenseId").asLong();
    }

    private List<Map<String, String>> standardItems() {
        return List.of(item("算力费用", COMPUTE_ITEM_AMOUNT), item("存储费用", STORAGE_ITEM_AMOUNT));
    }

    private Map<String, String> item(String name, String amount) {
        Map<String, String> item = new HashMap<>();
        item.put("name", name);
        item.put("amount", amount);
        return item;
    }

    private String expenseBody(List<Map<String, String>> items, List<String> evidenceUrls) throws Exception {
        List<Map<String, String>> evidences = new java.util.ArrayList<>();
        for (String url : evidenceUrls) {
            evidences.add(Map.of("evidenceUrl", url));
        }
        Map<String, Object> body = new HashMap<>();
        body.put("items", items);
        body.put("evidences", evidences);
        return objectMapper.writeValueAsString(body);
    }

    private String decisionBody(String action) throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("action", action);
        return objectMapper.writeValueAsString(body);
    }

    private String confirmationBody(String operationNumber) throws Exception {
        Map<String, String> body = new HashMap<>();
        if (operationNumber != null) {
            body.put("operationNumber", operationNumber);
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

    private void insertMembership(long teamId, long accountId) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, 'ACTIVE')",
                teamId, accountId);
    }

    /** 写入一条按卡计费的完整报价，预计总费用 0.50 × 1 卡 × 100 小时 + 20.00 + 10.00 = 80.00。 */
    private long insertOfferWithQuote() {
        int seq = ++offerSequence;
        String platformSource = "https://expense-conf-platform.example/seq-" + seq;
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('费用确认平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/expense-conf-a100-" + seq;
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://expense-conf-platform.example/a100-1-" + seq;
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 1, '8 vCPU / 32GB', ?, 'https://expense-conf-platform.example/a100-1/order',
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

    /** 失败后状态、两级预算与流水都没有部分写入。 */
    private void assertNothingSettled(long applicationId, long expenseId) {
        assertThat(expenseStatus(expenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(applicationStatus(applicationId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(APPROVED_AMOUNT);
        assertThat(teamConfirmedExpense()).isEqualByComparingTo("0.00");
        assertThat(projectConfirmedExpense()).isEqualByComparingTo("0.00");
        assertThat(budgetTransactionCount(applicationId)).isEqualTo(2);
    }

    private List<Long> submittedEvidenceIds(long expenseId) {
        return jdbcTemplate.queryForList("SELECT id FROM expense_evidence WHERE expense_id = ?",
                Long.class, expenseId);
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

    private void assertBothBudgetsSettled() {
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0.00");
        assertThat(teamConfirmedExpense()).isEqualByComparingTo(ACTUAL_AMOUNT);
        assertThat(projectConfirmedExpense()).isEqualByComparingTo(ACTUAL_AMOUNT);
    }

    private List<Map<String, Object>> budgetTransactionsOf(long applicationId) {
        return jdbcTemplate.queryForList("""
                SELECT id, operation_no, team_id, project_id, compute_application_id, expense_id, budget_object,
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

    private String expenseStatus(long expenseId) {
        return jdbcTemplate.queryForObject("SELECT status FROM expense WHERE id = ?", String.class, expenseId);
    }

    private String expenseColumn(long expenseId, String column) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM expense WHERE id = ?",
                String.class, expenseId);
    }

    private Long expenseColumnAsNumber(long expenseId, String column) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM expense WHERE id = ?",
                Long.class, expenseId);
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    // ---- HTTP ----

    private HttpResponse<String> confirm(long expenseId, String operationNumber, String sessionId) throws Exception {
        return post("/api/v1/expenses/" + expenseId + "/confirmation", confirmationBody(operationNumber), sessionId);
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
