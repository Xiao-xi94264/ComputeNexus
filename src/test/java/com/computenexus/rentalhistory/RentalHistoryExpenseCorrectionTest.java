package com.computenexus.rentalhistory;

import com.computenexus.support.AccountSessionFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 04 票验收：团队租借记录详情回查已结算费用的更正。
 *
 * <p>真实内嵌 Tomcat、真实 H2 与 Flyway 迁移：注册与登录走 {@code /api/v1/auth/*}，成员添加走
 * {@code /api/v1/teams/{id}/members}，申请、快照与已确认 75.00 的结算由数据库夹具准备，
 * 更正走 8-7 的 {@code POST /api/v1/expenses/{id}/corrections}，全部经正式 HTTP 入口。
 *
 * <p>一次详情查询同时得到原确认金额 75.00、差额 -15.00、当前金额 60.00 与更正原因
 * （规格第 2 节「已结算」行、第 6 节场景 3、ADR 0023）。更正记录随本人费用结果返回，
 * 负责人专有的预算流水仍只对负责人返回（规格第 1、4 节、ADR 0005）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:rental-history-correction;DB_CLOSE_DELAY=-1;MODE=MySQL")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RentalHistoryExpenseCorrectionTest {

    private static final String MEMBERS_PATH = "/api/v1/teams/%d/members";
    private static final String DETAIL_PATH = "/api/v1/teams/%d/rental-history/%d";
    private static final String CORRECTION_PATH = "/api/v1/expenses/%d/corrections";
    private static final Timestamp RECORDED_AT = Timestamp.valueOf("2026-01-02 00:00:00");
    private static final Timestamp CONFIRMED_AT = Timestamp.valueOf("2026-01-03 00:00:00");

    /** 已确认的实际费用：演示口径的 75.00。 */
    private static final String CONFIRMED_AMOUNT = "75.00";

    /** 更正后金额：减额 15.00。 */
    private static final String CORRECTED_AMOUNT = "60.00";

    private static final String QUOTE_SOURCE_URL = "https://correction.example/a100";
    private static final String CORRECTION_REASON = "第三方账单减免 15.00";

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private AccountSessionFixture accounts;
    private String ownerSession;
    private String memberSession;
    private long ownerId;
    private long memberId;
    private long teamId;
    private long projectId;
    private long offerId;

    @BeforeAll
    void prepareTeamAndCatalog() throws Exception {
        accounts = new AccountSessionFixture(port, objectMapper);
        ownerId = accounts.register("correction-owner");
        memberId = accounts.register("correction-member");
        accounts.register("correction-outsider");
        ownerSession = accounts.login("correction-owner");
        memberSession = accounts.login("correction-member");
        accounts.login("correction-outsider");
        teamId = insert("team", Map.of("name", "更正团队", "owner_account_id", ownerId,
                "simulated_business_data", true));
        projectId = insert("project", Map.of("name", "更正项目", "team_id", teamId));
        addMember(teamId, "correction-member", ownerSession);
        addMember(teamId, "correction-outsider", ownerSession);

        // 结算后两级已确认支出均为 75.00，占用已释放。
        jdbcTemplate.update("INSERT INTO team_budget (team_id, currency, total_budget, confirmed_expense, "
                + "occupied_budget) VALUES (?, 'CNY', ?, ?, 0)", teamId, new BigDecimal("1000.00"),
                new BigDecimal(CONFIRMED_AMOUNT));
        jdbcTemplate.update("INSERT INTO project_budget (team_id, project_id, project_limit, confirmed_expense, "
                + "occupied_budget) VALUES (?, ?, ?, ?, 0)", teamId, projectId, new BigDecimal("500.00"),
                new BigDecimal(CONFIRMED_AMOUNT));

        long platformId = insert("platform", Map.of("name", "更正平台",
                "source_url", "https://correction.example", "quote_validity_hours", 24));
        long gpuModelId = insert("gpu_model", Map.of("name", "A100", "parameters", "80 GB",
                "source_url", "https://gpu.example/correction-a100"));
        offerId = insert("offer", Map.of("platform_id", platformId, "gpu_model_id", gpuModelId,
                "gpu_count", 1, "configuration", "16 vCPU", "source_url", QUOTE_SOURCE_URL,
                "rental_entry_url", "https://correction.example/a100/rent", "entry_status", "CONFIRMED_AVAILABLE"));
    }

    /** 每个用例都从「已结算 75.00、占用已释放」的两级预算出发，避免用例间互相抬高已确认支出。 */
    @BeforeEach
    void resetConfirmedExpense() {
        jdbcTemplate.update("UPDATE team_budget SET confirmed_expense = ? WHERE team_id = ?",
                new BigDecimal(CONFIRMED_AMOUNT), teamId);
        jdbcTemplate.update("UPDATE project_budget SET confirmed_expense = ? WHERE project_id = ?",
                new BigDecimal(CONFIRMED_AMOUNT), projectId);
    }

    @Test
    void readsCorrectionAndDemoQuoteSnapshotInOneDetailQuery() throws Exception {
        long application = insertSettledApplication("op-corr-approve");
        long expense = insertSettledExpense(application, "op-corr-settle");
        insertOccupation(application, "op-corr-approve");

        // 正式 HTTP：已确认 75.00 的登记更正为 60.00。
        HttpResponse<String> correction = correct(expense, "op-corr-down", CORRECTED_AMOUNT, CORRECTION_REASON);
        assertThat(correction.statusCode()).as("更正应成功，实得 %s", correction.body()).isEqualTo(201);
        assertThat(data(correction).path("difference").decimalValue()).isEqualByComparingTo("-15.00");

        HttpResponse<String> ownerResponse = get(detailPath(teamId, application), ownerSession);
        assertThat(ownerResponse.statusCode()).isEqualTo(200);
        JsonNode detail = data(ownerResponse);
        assertThat(detail.path("simulatedBusinessData").booleanValue()).isTrue();
        JsonNode snapshot = detail.path("snapshot");
        assertThat(snapshot.path("sourceUrl").asText()).isEqualTo(QUOTE_SOURCE_URL);
        assertThat(Instant.parse(snapshot.path("verifiedAt").asText())).isEqualTo(RECORDED_AT.toInstant());
        JsonNode expenseNode = detail.path("expense");

        // 原确认金额、当前金额与更正差额同一次查询返回；原结算的释放额度与操作编号保持原样。
        assertThat(expenseNode.path("confirmedAmount").decimalValue()).isEqualByComparingTo(CONFIRMED_AMOUNT);
        assertThat(expenseNode.path("currentAmount").decimalValue()).isEqualByComparingTo(CORRECTED_AMOUNT);
        assertThat(expenseNode.path("releasedAmount").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(expenseNode.path("operationNumber").asText()).isEqualTo("op-corr-settle");
        assertThat(expenseNode.path("actualAmount").decimalValue()).isEqualByComparingTo(CONFIRMED_AMOUNT);

        JsonNode corrections = expenseNode.path("corrections");
        assertThat(corrections).hasSize(1);
        assertThat(corrections.get(0).path("difference").decimalValue()).isEqualByComparingTo("-15.00");
        assertThat(corrections.get(0).path("reason").asText()).isEqualTo(CORRECTION_REASON);
        assertThat(corrections.get(0).path("amountBefore").decimalValue()).isEqualByComparingTo(CONFIRMED_AMOUNT);
        assertThat(corrections.get(0).path("amountAfter").decimalValue()).isEqualByComparingTo(CORRECTED_AMOUNT);
        assertThat(corrections.get(0).path("operationNumber").asText()).isEqualTo("op-corr-down");
        assertThat(corrections.get(0).path("recordedAt").asText()).isNotBlank();

        assertThat(detail.path("budgetTransactions")).isNotEmpty();

        // 更正流水与更正记录同编号关联：团队与项目两条 CORRECTION 都按 75.00 → 60.00 记账。
        List<JsonNode> correctionRows = new java.util.ArrayList<>();
        detail.path("budgetTransactions").forEach(row -> {
            if (row.path("changeType").asText().equals("CORRECTION")) {
                correctionRows.add(row);
            }
        });
        assertThat(correctionRows).hasSize(2);
        for (JsonNode row : correctionRows) {
            assertThat(row.path("operationNumber").asText()).isEqualTo("op-corr-down");
            assertThat(row.path("expenseCorrectionId").asLong())
                    .isEqualTo(corrections.get(0).path("correctionId").asLong());
            assertThat(row.path("amountBefore").decimalValue()).isEqualByComparingTo(CONFIRMED_AMOUNT);
            assertThat(row.path("amountAfter").decimalValue()).isEqualByComparingTo(CORRECTED_AMOUNT);
        }

        // 普通成员查本人记录：本人费用结果含更正记录，仍不返回负责人专有的预算流水。
        HttpResponse<String> memberResponse = get(detailPath(teamId, application), memberSession);
        assertThat(memberResponse.statusCode()).isEqualTo(200);
        JsonNode memberExpense = data(memberResponse).path("expense");
        assertThat(memberExpense.path("confirmedAmount").decimalValue()).isEqualByComparingTo(CONFIRMED_AMOUNT);
        assertThat(memberExpense.path("currentAmount").decimalValue()).isEqualByComparingTo(CORRECTED_AMOUNT);
        assertThat(memberExpense.path("corrections")).hasSize(1);
        assertThat(memberExpense.path("corrections").get(0).path("reason").asText()).isEqualTo(CORRECTION_REASON);
        assertThat(data(memberResponse).has("budgetTransactions")).isFalse();
    }

    @Test
    void listsEachCorrectionWithItsOwnDifferenceAndReasonInWrittenOrder() throws Exception {
        long application = insertSettledApplication("op-chain-approve");
        long expense = insertSettledExpense(application, "op-chain-settle");

        assertThat(correct(expense, "op-chain-down", CORRECTED_AMOUNT, "第三方账单减免").statusCode())
                .isEqualTo(201);
        HttpResponse<String> increase = correct(expense, "op-chain-up", "80.00", "补记跨区流量");
        assertThat(increase.statusCode()).isEqualTo(201);
        assertThat(data(increase).path("difference").decimalValue()).isEqualByComparingTo("20.00");

        JsonNode expenseNode = data(get(detailPath(teamId, application), ownerSession)).path("expense");
        assertThat(expenseNode.path("confirmedAmount").decimalValue()).isEqualByComparingTo(CONFIRMED_AMOUNT);
        assertThat(expenseNode.path("currentAmount").decimalValue()).isEqualByComparingTo("80.00");
        assertThat(expenseNode.path("releasedAmount").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(expenseNode.path("operationNumber").asText()).isEqualTo("op-chain-settle");

        // 多笔更正按写入顺序逐笔给出差额与原因，后一笔的变动前等于前一笔的变动后。
        JsonNode corrections = expenseNode.path("corrections");
        assertThat(corrections).hasSize(2);
        assertThat(corrections.get(0).path("amountBefore").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(corrections.get(0).path("amountAfter").decimalValue()).isEqualByComparingTo(CORRECTED_AMOUNT);
        assertThat(corrections.get(0).path("difference").decimalValue()).isEqualByComparingTo("-15.00");
        assertThat(corrections.get(0).path("reason").asText()).isEqualTo("第三方账单减免");
        assertThat(corrections.get(1).path("amountBefore").decimalValue()).isEqualByComparingTo(CORRECTED_AMOUNT);
        assertThat(corrections.get(1).path("amountAfter").decimalValue()).isEqualByComparingTo("80.00");
        assertThat(corrections.get(1).path("difference").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(corrections.get(1).path("reason").asText()).isEqualTo("补记跨区流量");

        // 原确认金额不随更正变化，当前金额等于原确认金额加两笔差额。
        assertThat(expenseNode.path("actualAmount").decimalValue()).isEqualByComparingTo(CONFIRMED_AMOUNT);
        assertThat(expenseNode.path("confirmedAmount").decimalValue()
                .add(corrections.get(0).path("difference").decimalValue())
                .add(corrections.get(1).path("difference").decimalValue()))
                .isEqualByComparingTo(expenseNode.path("currentAmount").decimalValue());
    }

    @Test
    void showsEmptyCorrectionHistoryAndOmitsCorrectionFieldsBeforeSettlement() throws Exception {
        long application = insertSettledApplication("op-empty-approve");
        insertSettledExpense(application, "op-empty-settle");

        JsonNode settled = data(get(detailPath(teamId, application), ownerSession)).path("expense");
        assertThat(settled.path("corrections")).isEmpty();
        assertThat(settled.path("currentAmount").decimalValue()).isEqualByComparingTo(CONFIRMED_AMOUNT);
        assertThat(settled.path("confirmedAmount").decimalValue()).isEqualByComparingTo(CONFIRMED_AMOUNT);

        long pendingApplication = insert("compute_application", columns(
                "team_id", teamId, "project_id", projectId, "offer_id", offerId,
                "applicant_account_id", memberId, "handler_account_id", memberId,
                "requested_amount", new BigDecimal("100.00"), "approved_amount", new BigDecimal("100.00"),
                "currency", "CNY", "rental_duration_hours", new BigDecimal("100.00"),
                "status", "PENDING_EXPENSE_CONFIRMATION", "recorded_at", RECORDED_AT));
        long pendingExpense = insert("expense", Map.of(
                "application_id", pendingApplication, "registrar_account_id", memberId, "currency", "CNY",
                "actual_amount", new BigDecimal(CONFIRMED_AMOUNT), "status", "PENDING_EXPENSE_CONFIRMATION",
                "recorded_at", RECORDED_AT));
        insert("expense_item", Map.of("expense_id", pendingExpense, "name", "算力",
                "amount", new BigDecimal(CONFIRMED_AMOUNT)));

        // 尚未结算：既没有当前金额也没有更正记录，等待确认的登记只返回登记金额与状态。
        JsonNode pending = data(get(detailPath(teamId, pendingApplication), ownerSession)).path("expense");
        assertThat(pending.path("actualAmount").decimalValue()).isEqualByComparingTo(CONFIRMED_AMOUNT);
        assertThat(pending.has("confirmedAmount")).isFalse();
        assertThat(pending.has("currentAmount")).isFalse();
        assertThat(pending.has("corrections")).isFalse();
    }

    @Test
    void rejectsOutsidersAndKeepsLedgerUnchangedAfterReads() throws Exception {
        long application = insertSettledApplication("op-guard-approve");
        long expense = insertSettledExpense(application, "op-guard-settle");
        insertOccupation(application, "op-guard-approve");
        assertThat(correct(expense, "op-guard-down", CORRECTED_AMOUNT, CORRECTION_REASON).statusCode())
                .isEqualTo(201);

        Map<String, Object> ledgerBefore = ledgerSnapshot(application, expense);

        String outsiderSession = accounts.login("correction-outsider");
        HttpResponse<String> outsider = get(detailPath(teamId, application), outsiderSession);
        assertError(outsider, 404, "RENTAL_RECORD_NOT_FOUND");
        assertThat(outsider.body()).doesNotContain(CORRECTION_REASON);

        long otherOwnerId = accounts.register("correction-other-owner");
        String otherOwnerSession = accounts.login("correction-other-owner");
        long otherTeam = insert("team", Map.of("name", "更正外部团队", "owner_account_id", otherOwnerId));
        assertError(get(detailPath(otherTeam, application), otherOwnerSession), 404, "RENTAL_RECORD_NOT_FOUND");
        assertError(get(detailPath(teamId, application), null), 401, "AUTH_REQUIRED");

        // 有权读取的两次查询不写入任何账务：登记、更正记录、预算流水与两级预算保持一致。
        assertThat(get(detailPath(teamId, application), ownerSession).statusCode()).isEqualTo(200);
        assertThat(get(detailPath(teamId, application), memberSession).statusCode()).isEqualTo(200);
        assertThat(ledgerSnapshot(application, expense)).isEqualTo(ledgerBefore);

        JsonNode expenseNode = data(get(detailPath(teamId, application), ownerSession)).path("expense");
        assertThat(expenseNode.path("currentAmount").decimalValue()).isEqualByComparingTo(CORRECTED_AMOUNT);
        assertThat(expenseNode.path("corrections")).hasSize(1);
    }

    private long insertSettledApplication(String approveOperation) {
        long application = insert("compute_application", columns(
                "team_id", teamId, "project_id", projectId, "offer_id", offerId,
                "applicant_account_id", memberId, "handler_account_id", memberId,
                "requested_amount", new BigDecimal("100.00"), "approved_amount", new BigDecimal("100.00"),
                "currency", "CNY", "rental_duration_hours", new BigDecimal("100.00"),
                "status", "SETTLED", "recorded_at", RECORDED_AT));
        insert("application_snapshot", columns(
                "application_id", application, "offer_id", offerId, "platform_name", "更正平台",
                "gpu_model_name", "A100", "gpu_count", 1, "configuration", "16 vCPU",
                "rental_duration_hours", new BigDecimal("100.00"), "currency", "CNY",
                "billing_mode", "按卡时", "unit_price", new BigDecimal("1.00"),
                "fixed_fee", new BigDecimal("0.00"), "billing_quantity", new BigDecimal("100.0000"),
                "mandatory_fee", new BigDecimal("0.00"), "source_url", QUOTE_SOURCE_URL,
                "verified_at", RECORDED_AT, "requested_amount", new BigDecimal("100.00"), "revision", 1,
                "estimated_total_cost", new BigDecimal("100.00"), "recorded_at", RECORDED_AT));
        insert("approval_record", columns(
                "application_id", application, "operation_no", approveOperation, "action", "APPROVE",
                "approver_account_id", ownerId, "owner_self_review", false,
                "approved_amount", new BigDecimal("100.00"), "recorded_at", RECORDED_AT));
        return application;
    }

    /** 已确认 75.00 的结算：释放 25.00，保留本次结算的操作编号。 */
    private long insertSettledExpense(long application, String settleOperation) {
        long expense = insert("expense", Map.of(
                "application_id", application, "registrar_account_id", memberId, "currency", "CNY",
                "actual_amount", new BigDecimal(CONFIRMED_AMOUNT), "status", "SETTLED",
                "confirmed_by_account_id", ownerId, "operation_no", settleOperation,
                "confirmed_at", CONFIRMED_AT, "released_amount", new BigDecimal("25.00"),
                "recorded_at", RECORDED_AT));
        insert("expense_item", Map.of("expense_id", expense, "name", "算力",
                "amount", new BigDecimal("60.00")));
        insert("expense_item", Map.of("expense_id", expense, "name", "存储",
                "amount", new BigDecimal("15.00")));
        insert("expense_evidence", Map.of("expense_id", expense,
                "evidence_url", "https://correction.example/receipt", "recorded_at", RECORDED_AT));
        return expense;
    }

    /** 审批占用与结算两条历史流水，用来验证读取不改写既有账目。 */
    private void insertOccupation(long application, String approveOperation) {
        insert("budget_transaction", Map.of("operation_no", approveOperation, "team_id", teamId,
                "project_id", projectId, "compute_application_id", application, "budget_object", "TEAM",
                "change_type", "OCCUPY", "amount_before", 0, "amount_after", 100, "recorded_at", RECORDED_AT));
    }

    /**
     * 账本快照：登记、更正记录、按申请的预算流水与两级预算。
     *
     * <p>读取前后的快照必须逐字段相等，证明详情查询只读。
     */
    private Map<String, Object> ledgerSnapshot(long application, long expense) {
        return Map.of(
                "expense", jdbcTemplate.queryForList("""
                        SELECT status, actual_amount, released_amount, operation_no, confirmed_at,
                               confirmed_by_account_id
                        FROM expense WHERE id = ?
                        """, expense),
                "corrections", jdbcTemplate.queryForList("""
                        SELECT id, operation_no, amount_before, amount_after, difference, reason
                        FROM expense_correction WHERE expense_id = ? ORDER BY id
                        """, expense),
                "transactions", jdbcTemplate.queryForList("""
                        SELECT id, operation_no, budget_object, change_type, amount_before, amount_after
                        FROM budget_transaction WHERE compute_application_id = ? ORDER BY id
                        """, application),
                "teamBudget", jdbcTemplate.queryForList("""
                        SELECT total_budget, confirmed_expense, occupied_budget
                        FROM team_budget WHERE team_id = ?
                        """, teamId),
                "projectBudget", jdbcTemplate.queryForList("""
                        SELECT project_limit, confirmed_expense, occupied_budget
                        FROM project_budget WHERE project_id = ?
                        """, projectId));
    }

    private HttpResponse<String> correct(long expense, String operation, String amount, String reason)
            throws Exception {
        return send(request(CORRECTION_PATH.formatted(expense), ownerSession)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(Map.of(
                        "operationNumber", operation, "correctedAmount", amount, "reason", reason)))));
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private void addMember(long team, String username, String session) throws Exception {
        HttpResponse<String> response = send(request(MEMBERS_PATH.formatted(team), session)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(Map.of("username", username)))));
        assertThat(response.statusCode()).isEqualTo(201);
    }

    /** 列数超过 {@code Map.of} 的十对上限时按写入顺序组装列值。 */
    private Map<String, Object> columns(Object... keyValues) {
        Map<String, Object> columns = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            columns.put((String) keyValues[i], keyValues[i + 1]);
        }
        return columns;
    }

    private long insert(String table, Map<String, ?> columns) {
        return new SimpleJdbcInsert(jdbcTemplate).withTableName(table)
                .usingColumns(columns.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id").executeAndReturnKey(columns).longValue();
    }

    private String detailPath(long team, long application) {
        return DETAIL_PATH.formatted(team, application);
    }

    private HttpResponse<String> get(String path, String session) throws Exception {
        return send(request(path, session).GET());
    }

    private HttpRequest.Builder request(String path, String session) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(accounts.url(path)));
        if (session != null) {
            request.header("Cookie", "JSESSIONID=" + session);
        }
        return request;
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response) throws Exception {
        return objectMapper.readTree(response.body()).path("data");
    }
}
