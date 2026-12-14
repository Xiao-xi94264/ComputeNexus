package com.computenexus.rentalhistory;

import com.computenexus.support.AccountSessionFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:rental-history-detail;DB_CLOSE_DELAY=-1;MODE=MySQL")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RentalHistoryDetailTest {

    private static final String MEMBERS_PATH = "/api/v1/teams/%d/members";
    private static final String DETAIL_PATH = "/api/v1/teams/%d/rental-history/%d";
    private static final Timestamp RECORDED_AT = Timestamp.valueOf("2026-01-02 00:00:00");
    private static final Timestamp CONFIRMED_AT = Timestamp.valueOf("2026-01-03 00:00:00");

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
    private long platformId;
    private long gpuModelId;

    @BeforeAll
    void prepareTeamAndCatalog() throws Exception {
        accounts = new AccountSessionFixture(port, objectMapper);
        ownerId = accounts.register("detail-owner");
        memberId = accounts.register("detail-member");
        ownerSession = accounts.login("detail-owner");
        memberSession = accounts.login("detail-member");
        teamId = insertTeam("详情团队", ownerId);
        projectId = insert("project", Map.of("name", "详情项目", "team_id", teamId));
        addMember(teamId, "detail-member", ownerSession);

        platformId = insert("platform", Map.of("name", "详情平台",
                "source_url", "https://detail.example", "quote_validity_hours", 24));
        gpuModelId = insert("gpu_model", Map.of("name", "A100", "parameters", "80 GB",
                "source_url", "https://gpu.example/detail-a100"));
        offerId = insert("offer", Map.of("platform_id", platformId, "gpu_model_id", gpuModelId,
                "gpu_count", 1, "configuration", "16 vCPU", "source_url", "https://detail.example/a100",
                "rental_entry_url", "https://detail.example/a100/rent", "entry_status", "CONFIRMED_AVAILABLE"));
    }

    @Test
    void marksSimulatedTeamRecordWhileKeepingSavedQuoteSourceAndVerificationTime() throws Exception {
        long simulatedTeam = insertTeam("演示详情团队", ownerId);
        jdbcTemplate.update("UPDATE team SET simulated_business_data = TRUE WHERE id = ?", simulatedTeam);
        long simulatedProject = insert("project", Map.of("name", "演示详情项目", "team_id", simulatedTeam));
        long application = insertApplication(simulatedTeam, simulatedProject, memberId, "SETTLED", "100.00");
        insertSnapshot(application, "详情平台", "16 vCPU", "1.00");
        insertSettledExpense(application, "75.00", "25.00", "op-demo-settle");

        JsonNode simulated = data(get(detailPath(simulatedTeam, application), ownerSession));
        assertThat(simulated.path("simulatedBusinessData").asBoolean()).isTrue();
        assertThat(simulated.path("status").asText()).isEqualTo("SETTLED");
        assertThat(simulated.path("expense").path("status").asText()).isEqualTo("SETTLED");
        // 标记不替换快照：同一条记录仍返回提交时保存的公开报价来源与核验时间。
        assertThat(simulated.path("snapshot").path("sourceUrl").asText())
                .isEqualTo("https://detail.example/a100");
        assertThat(Instant.parse(simulated.path("snapshot").path("verifiedAt").asText()))
                .isEqualTo(RECORDED_AT.toInstant());

        long normalApplication = insertApplication(teamId, projectId, memberId, "APPROVED", "100.00");
        JsonNode normal = data(get(detailPath(teamId, normalApplication), ownerSession));
        assertThat(normal.path("simulatedBusinessData").asBoolean()).isFalse();
    }

    @Test
    void ownerReadsSavedSnapshotApprovalsSettlementAndRelatedBudgetTransactions() throws Exception {
        long application = insertApplication(teamId, projectId, memberId, "SETTLED", "100.00");
        insertSnapshot(application, "详情平台", "16 vCPU", "1.00");
        insertApproval(application, "APPROVE", "100.00", "op-detail-approve", RECORDED_AT);
        long expense = insertSettledExpense(application, "75.00", "25.00", "op-detail-settle");
        insert("budget_transaction", Map.of("operation_no", "op-detail-approve", "team_id", teamId,
                "project_id", projectId, "compute_application_id", application, "budget_object", "TEAM",
                "change_type", "OCCUPY", "amount_before", 0, "amount_after", 100, "recorded_at", RECORDED_AT));
        insert("budget_transaction", Map.of("operation_no", "op-detail-approve", "team_id", teamId,
                "project_id", projectId, "compute_application_id", application, "budget_object", "PROJECT",
                "change_type", "OCCUPY", "amount_before", 0, "amount_after", 100, "recorded_at", RECORDED_AT));
        insert("budget_transaction", Map.of("operation_no", "op-detail-settle", "team_id", teamId,
                "project_id", projectId, "compute_application_id", application, "expense_id", expense,
                "budget_object", "TEAM", "change_type", "SETTLE", "amount_before", 100, "amount_after", 0,
                "recorded_at", CONFIRMED_AT));
        insert("budget_transaction", Map.of("operation_no", "op-detail-settle", "team_id", teamId,
                "project_id", projectId, "compute_application_id", application, "expense_id", expense,
                "budget_object", "PROJECT", "change_type", "SETTLE", "amount_before", 100, "amount_after", 0,
                "recorded_at", CONFIRMED_AT));

        HttpResponse<String> response = get(detailPath(teamId, application), ownerSession);
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode detail = data(response);

        assertThat(detail.path("applicationId").asLong()).isEqualTo(application);
        assertThat(detail.path("teamId").asLong()).isEqualTo(teamId);
        assertThat(detail.path("projectName").asText()).isEqualTo("详情项目");
        assertThat(detail.path("applicantUsername").asText()).isEqualTo("detail-member");
        assertThat(detail.path("status").asText()).isEqualTo("SETTLED");
        assertThat(detail.path("approvedAmount").decimalValue()).isEqualByComparingTo("100.00");

        JsonNode snapshot = detail.path("snapshot");
        assertThat(snapshot.path("platformName").asText()).isEqualTo("详情平台");
        assertThat(snapshot.path("gpuModelName").asText()).isEqualTo("A100");
        assertThat(snapshot.path("configuration").asText()).isEqualTo("16 vCPU");
        assertThat(snapshot.path("unitPrice").decimalValue()).isEqualByComparingTo("1.00");
        assertThat(snapshot.path("revision").asInt()).isEqualTo(1);
        assertThat(snapshot.path("estimatedTotalCost").decimalValue()).isEqualByComparingTo("100.00");

        JsonNode approvals = detail.path("approvalRecords");
        assertThat(approvals).hasSize(1);
        assertThat(approvals.get(0).path("action").asText()).isEqualTo("APPROVE");
        assertThat(approvals.get(0).path("approverAccountId").asLong()).isEqualTo(ownerId);
        assertThat(approvals.get(0).path("approvedAmount").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(approvals.get(0).path("operationNumber").asText()).isEqualTo("op-detail-approve");

        JsonNode expenseNode = detail.path("expense");
        assertThat(expenseNode.path("expenseId").asLong()).isEqualTo(expense);
        assertThat(expenseNode.path("status").asText()).isEqualTo("SETTLED");
        assertThat(expenseNode.path("actualAmount").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(expenseNode.path("confirmedAmount").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(expenseNode.path("releasedAmount").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(expenseNode.path("items")).hasSize(2);
        assertThat(expenseNode.path("evidences").get(0).path("evidenceUrl").asText())
                .isEqualTo("https://detail.example/receipt");
        assertThat(detail.path("expenseStatusLabel").isMissingNode()).isTrue();

        JsonNode ledger = detail.path("budgetTransactions");
        assertThat(ledger).hasSize(4);
        assertThat(ledger.get(0).path("changeType").asText()).isEqualTo("OCCUPY");
        assertThat(ledger.get(2).path("changeType").asText()).isEqualTo("SETTLE");
        assertThat(ledger.get(2).path("expenseId").asLong()).isEqualTo(expense);
        assertThat(ledger.get(2).path("operationNumber").asText()).isEqualTo("op-detail-settle");
        assertThat(ledger.get(2).path("amountBefore").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(ledger.get(3).path("budgetObject").asText()).isEqualTo("PROJECT");
    }

    @Test
    void memberReadsOwnExpenseResultWithoutOwnerOnlyBudgetTransactions() throws Exception {
        long application = insertApplication(teamId, projectId, memberId, "SETTLED", "100.00");
        insertSnapshot(application, "详情平台", "16 vCPU", "1.00");
        insertApproval(application, "APPROVE", "100.00", "op-member-approve", RECORDED_AT);
        long expense = insertSettledExpense(application, "75.00", "25.00", "op-member-settle");
        insert("budget_transaction", Map.of("operation_no", "op-member-approve", "team_id", teamId,
                "project_id", projectId, "compute_application_id", application, "budget_object", "TEAM",
                "change_type", "OCCUPY", "amount_before", 0, "amount_after", 100, "recorded_at", RECORDED_AT));
        insert("budget_transaction", Map.of("operation_no", "op-member-settle", "team_id", teamId,
                "project_id", projectId, "compute_application_id", application, "expense_id", expense,
                "budget_object", "TEAM", "change_type", "SETTLE", "amount_before", 100, "amount_after", 0,
                "recorded_at", CONFIRMED_AT));

        HttpResponse<String> response = get(detailPath(teamId, application), memberSession);
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode detail = data(response);

        JsonNode expenseNode = detail.path("expense");
        assertThat(expenseNode.path("expenseId").asLong()).isEqualTo(expense);
        assertThat(expenseNode.path("status").asText()).isEqualTo("SETTLED");
        assertThat(expenseNode.path("confirmedAmount").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(expenseNode.path("releasedAmount").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(expenseNode.path("evidences").get(0).path("evidenceUrl").asText())
                .isEqualTo("https://detail.example/receipt");
        assertThat(detail.path("approvalRecords")).hasSize(1);

        assertThat(detail.has("budgetTransactions")).isFalse();
        assertThat(response.body()).doesNotContain("budgetTransactions")
                .doesNotContain("changeType")
                .doesNotContain("budgetObject")
                .doesNotContain("amountBefore");

        HttpResponse<String> ownerResponse = get(detailPath(teamId, application), ownerSession);
        assertThat(data(ownerResponse).path("budgetTransactions")).hasSize(2);
    }

    @Test
    void rejectsOtherMembersCrossTeamOwnersRemovedMembersAndAnonymousReaders() throws Exception {
        long application = insertApplication(teamId, projectId, memberId, "APPROVED", "100.00");
        long otherOwnerId = accounts.register("detail-other-owner");
        long otherMemberId = accounts.register("detail-other-member");
        long removedMemberId = accounts.register("detail-removed-member");
        String otherOwnerSession = accounts.login("detail-other-owner");
        String otherMemberSession = accounts.login("detail-other-member");
        String removedMemberSession = accounts.login("detail-removed-member");
        addMember(teamId, "detail-other-member", ownerSession);
        long removedTeam = insertTeam("移除成员团队", otherOwnerId);
        long removedProject = insert("project", Map.of("name", "移除成员项目", "team_id", removedTeam));
        long removedMembership = addMember(removedTeam, "detail-removed-member", otherOwnerSession);
        long removedApplication = insertApplication(removedTeam, removedProject, removedMemberId, "APPROVED", "100.00");
        long otherTeam = insertTeam("详情外部团队", otherOwnerId);
        long otherProject = insert("project", Map.of("name", "外部项目", "team_id", otherTeam));
        long otherTeamApplication = insertApplication(otherTeam, otherProject, otherMemberId, "APPROVED", "100.00");

        assertError(get(detailPath(teamId, application), otherMemberSession), 404, "RENTAL_RECORD_NOT_FOUND");
        assertError(get(detailPath(teamId, application), otherOwnerSession), 404, "RENTAL_RECORD_NOT_FOUND");
        assertError(get(detailPath(otherTeam, application), ownerSession), 404, "RENTAL_RECORD_NOT_FOUND");
        assertError(get(detailPath(otherTeam, otherTeamApplication), ownerSession), 404, "RENTAL_RECORD_NOT_FOUND");
        assertError(get(detailPath(teamId, application), null), 401, "AUTH_REQUIRED");
        assertError(get("/api/v1/teams/abc/rental-history/" + application, ownerSession), 400, "INVALID_INPUT");
        assertError(get("/api/v1/teams/" + teamId + "/rental-history/abc", ownerSession), 404, "RENTAL_RECORD_NOT_FOUND");

        HttpResponse<String> removal = send(request(
                MEMBERS_PATH.formatted(removedTeam) + "/" + removedMembership + "/removal", otherOwnerSession)
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(removal.statusCode()).isEqualTo(200);
        assertError(get(detailPath(removedTeam, removedApplication), removedMemberSession), 404,
                "RENTAL_RECORD_NOT_FOUND");
        assertThat(get(detailPath(removedTeam, removedApplication), otherOwnerSession).statusCode()).isEqualTo(200);

        assertThat(get(detailPath(teamId, application), ownerSession).statusCode()).isEqualTo(200);
        assertThat(get(detailPath(teamId, application), memberSession).statusCode()).isEqualTo(200);
    }

    @Test
    void showsMissingExpenseLabelAndKeepsSavedSnapshotAfterQuoteUpdate() throws Exception {
        long updatedPlatform = insert("platform", Map.of("name", "报价更新平台",
                "source_url", "https://quote-update.example", "quote_validity_hours", 24));
        long updatedGpu = insert("gpu_model", Map.of("name", "A100", "parameters", "80 GB",
                "source_url", "https://gpu.example/quote-update"));
        long updatedOffer = insert("offer", Map.of("platform_id", updatedPlatform, "gpu_model_id", updatedGpu,
                "gpu_count", 1, "configuration", "16 vCPU", "source_url", "https://quote-update.example/a100",
                "entry_status", "CONFIRMED_AVAILABLE"));
        long application = insertApplication(teamId, projectId, memberId, "APPROVED", "100.00", updatedOffer);
        insertSnapshot(application, updatedOffer, "报价更新平台", "16 vCPU", "1.00");

        jdbcTemplate.update("UPDATE offer SET configuration = ? WHERE id = ?", "32 vCPU", updatedOffer);
        jdbcTemplate.update("UPDATE gpu_model SET name = ? WHERE id = ?", "H100", updatedGpu);
        insert("reference_quote", Map.of("offer_id", updatedOffer, "source_url", "https://quote-update.example/a100",
                "currency", "CNY", "billing_mode", "按卡时", "unit_price", new BigDecimal("2.00"),
                "verified_at", Timestamp.valueOf("2026-02-01 00:00:00"),
                "expires_at", Timestamp.valueOf("2026-03-01 00:00:00")));
        assertThat(jdbcTemplate.queryForObject("SELECT configuration FROM offer WHERE id = ?", String.class,
                updatedOffer)).isEqualTo("32 vCPU");
        assertThat(jdbcTemplate.queryForObject("SELECT unit_price FROM reference_quote WHERE offer_id = ?",
                BigDecimal.class, updatedOffer)).isEqualByComparingTo("2.00");

        HttpResponse<String> response = get(detailPath(teamId, application), ownerSession);
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode detail = data(response);

        assertThat(detail.path("expenseStatusLabel").asText()).isEqualTo("尚无费用登记");
        assertThat(detail.has("expense")).isFalse();
        assertThat(detail.path("approvalRecords")).isEmpty();
        assertThat(detail.path("budgetTransactions")).isEmpty();

        JsonNode snapshot = detail.path("snapshot");
        assertThat(snapshot.path("configuration").asText()).isEqualTo("16 vCPU");
        assertThat(snapshot.path("gpuModelName").asText()).isEqualTo("A100");
        assertThat(snapshot.path("platformName").asText()).isEqualTo("报价更新平台");
        assertThat(snapshot.path("unitPrice").decimalValue()).isEqualByComparingTo("1.00");

        HttpResponse<String> memberResponse = get(detailPath(teamId, application), memberSession);
        assertThat(data(memberResponse).path("expenseStatusLabel").asText()).isEqualTo("尚无费用登记");
    }

    @Test
    void showsUnsettledExpenseWithoutSettlementAmountsAndRealStatusOfRejectedRecord() throws Exception {
        long pending = insertApplication(teamId, projectId, memberId, "PENDING_EXPENSE_CONFIRMATION", "100.00");
        insertSnapshot(pending, offerId, "详情平台", "16 vCPU", "1.00");
        insertApproval(pending, "APPROVE", "100.00", "op-pending-approve", RECORDED_AT);
        long pendingExpense = insert("expense", Map.of(
                "application_id", pending, "registrar_account_id", memberId, "currency", "CNY",
                "actual_amount", new BigDecimal("75.00"), "status", "PENDING_EXPENSE_CONFIRMATION",
                "recorded_at", RECORDED_AT));
        insert("expense_item", Map.of("expense_id", pendingExpense, "name", "算力",
                "amount", new BigDecimal("75.00")));
        insert("expense_evidence", Map.of("expense_id", pendingExpense,
                "evidence_url", "https://detail.example/pending-receipt", "recorded_at", RECORDED_AT));
        insert("budget_transaction", Map.of("operation_no", "op-pending-approve", "team_id", teamId,
                "project_id", projectId, "compute_application_id", pending, "budget_object", "TEAM",
                "change_type", "OCCUPY", "amount_before", 0, "amount_after", 100, "recorded_at", RECORDED_AT));

        JsonNode pendingDetail = data(get(detailPath(teamId, pending), ownerSession));
        assertThat(pendingDetail.path("status").asText()).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(pendingDetail.has("expenseStatusLabel")).isFalse();
        JsonNode pendingExpenseNode = pendingDetail.path("expense");
        assertThat(pendingExpenseNode.path("status").asText()).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(pendingExpenseNode.path("actualAmount").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(pendingExpenseNode.has("confirmedAmount")).isFalse();
        assertThat(pendingExpenseNode.has("releasedAmount")).isFalse();
        assertThat(pendingExpenseNode.path("evidences").get(0).path("evidenceUrl").asText())
                .isEqualTo("https://detail.example/pending-receipt");
        assertThat(pendingDetail.path("budgetTransactions")).hasSize(1);

        long rejected = insertApplication(teamId, projectId, memberId, "REJECTED", null);
        insertSnapshot(rejected, offerId, "详情平台", "16 vCPU", "1.00");
        insertApproval(rejected, "REJECT", null, "op-rejected", RECORDED_AT);
        JsonNode rejectedDetail = data(get(detailPath(teamId, rejected), ownerSession));
        assertThat(rejectedDetail.path("status").asText()).isEqualTo("REJECTED");
        assertThat(rejectedDetail.path("expenseStatusLabel").asText()).isEqualTo("尚无费用登记");
        assertThat(rejectedDetail.has("expense")).isFalse();
        assertThat(rejectedDetail.path("approvalRecords").get(0).path("action").asText()).isEqualTo("REJECT");
        assertThat(rejectedDetail.path("budgetTransactions")).isEmpty();

        JsonNode memberRejected = data(get(detailPath(teamId, rejected), memberSession));
        assertThat(memberRejected.has("budgetTransactions")).isFalse();
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private long insertTeam(String name, long owner) {
        return insert("team", Map.of("name", name, "owner_account_id", owner));
    }

    private long addMember(long team, String username, String session) throws Exception {
        HttpResponse<String> response = send(request(MEMBERS_PATH.formatted(team), session)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(Map.of("username", username)))));
        assertThat(response.statusCode()).isEqualTo(201);
        return data(response).path("id").asLong();
    }

    private long insertApplication(long team, long project, long applicant, String status, String approvedAmount) {
        return insertApplication(team, project, applicant, status, approvedAmount, offerId);
    }

    private long insertApplication(long team, long project, long applicant, String status, String approvedAmount,
                                   long offer) {
        return insert("compute_application", columns(
                "team_id", team, "project_id", project, "offer_id", offer,
                "applicant_account_id", applicant, "handler_account_id", applicant,
                "requested_amount", new BigDecimal("100.00"),
                "approved_amount", approvedAmount == null ? null : new BigDecimal(approvedAmount),
                "currency", "CNY", "rental_duration_hours", new BigDecimal("100.00"),
                "status", status, "recorded_at", RECORDED_AT));
    }

    private long insertSnapshot(long application, String platformName, String configuration, String unitPrice) {
        return insertSnapshot(application, offerId, platformName, configuration, unitPrice);
    }

    private long insertSnapshot(long application, long offer, String platformName, String configuration,
                                String unitPrice) {
        return insert("application_snapshot", columns(
                "application_id", application, "offer_id", offer, "platform_name", platformName,
                "gpu_model_name", "A100", "gpu_count", 1, "configuration", configuration,
                "rental_duration_hours", new BigDecimal("100.00"), "currency", "CNY",
                "billing_mode", "按卡时", "unit_price", new BigDecimal(unitPrice),
                "fixed_fee", new BigDecimal("0.00"), "billing_quantity", new BigDecimal("100.0000"),
                "mandatory_fee", new BigDecimal("0.00"), "source_url", "https://detail.example/a100",
                "verified_at", RECORDED_AT, "requested_amount", new BigDecimal("100.00"), "revision", 1,
                "estimated_total_cost", new BigDecimal("100.00"), "recorded_at", RECORDED_AT));
    }

    /** 列数超过 {@code Map.of} 的十对上限时按写入顺序组装列值。 */
    private Map<String, Object> columns(Object... keyValues) {
        Map<String, Object> columns = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            columns.put((String) keyValues[i], keyValues[i + 1]);
        }
        return columns;
    }

    private long insertApproval(long application, String action, String approvedAmount, String operationNumber,
                                Timestamp recordedAt) {
        return insert("approval_record", columns(
                "application_id", application, "operation_no", operationNumber, "action", action,
                "approver_account_id", ownerId, "owner_self_review", false,
                "approved_amount", approvedAmount == null ? null : new BigDecimal(approvedAmount),
                "recorded_at", recordedAt));
    }

    private long insertSettledExpense(long application, String actualAmount, String releasedAmount,
                                      String operationNumber) {
        long expense = insert("expense", Map.of(
                "application_id", application, "registrar_account_id", memberId,
                "currency", "CNY", "actual_amount", new BigDecimal(actualAmount), "status", "SETTLED",
                "confirmed_by_account_id", ownerId, "operation_no", operationNumber,
                "confirmed_at", CONFIRMED_AT, "released_amount", new BigDecimal(releasedAmount),
                "recorded_at", RECORDED_AT));
        insert("expense_item", Map.of("expense_id", expense, "name", "算力",
                "amount", new BigDecimal("60.00")));
        insert("expense_item", Map.of("expense_id", expense, "name", "存储",
                "amount", new BigDecimal("15.00")));
        insert("expense_evidence", Map.of("expense_id", expense,
                "evidence_url", "https://detail.example/receipt", "recorded_at", RECORDED_AT));
        return expense;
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
