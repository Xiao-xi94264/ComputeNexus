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

/**
 * 演示标记的验收对照：同一账号分别读取演示团队与普通团队的费用详情、租借列表和记录详情，
 * 三处标记必须与所属团队一致（ADR 0026）。
 *
 * <p>演示团队的费用与租借记录标为模拟业务数据；普通团队不得被标成模拟。标记只做标注，
 * 同一条记录仍返回提交时保存的公开报价来源与核验时间，权限、分页与状态沿用各入口既有口径。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:demo-record-label;DB_CLOSE_DELAY=-1;MODE=MySQL")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DemoRecordLabelTest {

    private static final String LIST_PATH = "/api/v1/teams/%d/rental-history";
    private static final String DETAIL_PATH = "/api/v1/teams/%d/rental-history/%d";
    private static final String EXPENSE_PATH = "/api/v1/applications/%d/expense";
    private static final Timestamp RECORDED_AT = Timestamp.valueOf("2026-01-02 00:00:00");
    private static final Timestamp CONFIRMED_AT = Timestamp.valueOf("2026-01-03 00:00:00");
    private static final Timestamp DEMO_VERIFIED_AT = Timestamp.valueOf("2026-01-01 08:30:00");
    private static final Timestamp NORMAL_VERIFIED_AT = Timestamp.valueOf("2025-12-20 09:15:00");
    private static final String DEMO_SOURCE_URL = "https://demo.example/a100/quote";
    private static final String NORMAL_SOURCE_URL = "https://normal.example/a100/quote";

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
    private long demoTeamId;
    private long demoApplicationId;
    private long normalTeamId;
    private long normalApplicationId;

    @BeforeAll
    void prepareDemoAndNormalTeam() throws Exception {
        accounts = new AccountSessionFixture(port, objectMapper);
        ownerId = accounts.register("label-owner");
        memberId = accounts.register("label-member");
        ownerSession = accounts.login("label-owner");
        memberSession = accounts.login("label-member");

        long platformId = insert("platform", Map.of("name", "标记对照平台",
                "source_url", "https://marker.example", "quote_validity_hours", 24));
        long gpuModelId = insert("gpu_model", Map.of("name", "A100", "parameters", "80 GB",
                "source_url", "https://gpu.example/marker-a100"));
        long offerId = insert("offer", Map.of("platform_id", platformId, "gpu_model_id", gpuModelId,
                "gpu_count", 1, "configuration", "16 vCPU", "source_url", DEMO_SOURCE_URL,
                "entry_status", "CONFIRMED_AVAILABLE"));

        demoTeamId = insert("team", Map.of("name", "演示租借团队", "owner_account_id", ownerId,
                "simulated_business_data", true));
        normalTeamId = insert("team", Map.of("name", "普通租借团队", "owner_account_id", ownerId,
                "simulated_business_data", false));
        long demoProjectId = insert("project", Map.of("name", "演示项目", "team_id", demoTeamId));
        long normalProjectId = insert("project", Map.of("name", "普通项目", "team_id", normalTeamId));
        addMember(demoTeamId, "label-member", ownerSession);
        addMember(normalTeamId, "label-member", ownerSession);

        demoApplicationId = insertSettledRecord(demoTeamId, demoProjectId, offerId, DEMO_SOURCE_URL,
                DEMO_VERIFIED_AT, "CNY");
        normalApplicationId = insertSettledRecord(normalTeamId, normalProjectId, offerId, NORMAL_SOURCE_URL,
                NORMAL_VERIFIED_AT, "HKD");
    }

    @Test
    void marksDemoTeamExpenseListAndDetailConsistentlyAndLeavesNormalTeamUnmarked() throws Exception {
        JsonNode demoExpense = data(get(EXPENSE_PATH.formatted(demoApplicationId), memberSession));
        JsonNode demoList = data(get(LIST_PATH.formatted(demoTeamId), memberSession));
        JsonNode demoDetail = data(get(DETAIL_PATH.formatted(demoTeamId, demoApplicationId), memberSession));

        assertThat(demoExpense.path("simulatedBusinessData").asBoolean()).isTrue();
        assertThat(demoList.path("items")).hasSize(1);
        assertThat(demoList.path("items").get(0).path("simulatedBusinessData").asBoolean()).isTrue();
        assertThat(demoDetail.path("simulatedBusinessData").asBoolean()).isTrue();

        JsonNode normalExpense = data(get(EXPENSE_PATH.formatted(normalApplicationId), memberSession));
        JsonNode normalList = data(get(LIST_PATH.formatted(normalTeamId), memberSession));
        JsonNode normalDetail = data(get(DETAIL_PATH.formatted(normalTeamId, normalApplicationId), memberSession));

        assertThat(normalExpense.path("simulatedBusinessData").asBoolean()).isFalse();
        assertThat(normalList.path("items")).hasSize(1);
        assertThat(normalList.path("items").get(0).path("simulatedBusinessData").asBoolean()).isFalse();
        assertThat(normalDetail.path("simulatedBusinessData").asBoolean()).isFalse();
    }

    @Test
    void keepsSavedQuoteSourceVerificationTimeStatusAndPaginationOnMarkedRecords() throws Exception {
        JsonNode demoDetail = data(get(DETAIL_PATH.formatted(demoTeamId, demoApplicationId), memberSession));
        JsonNode snapshot = demoDetail.path("snapshot");
        assertThat(snapshot.path("sourceUrl").asText()).isEqualTo(DEMO_SOURCE_URL);
        assertThat(Instant.parse(snapshot.path("verifiedAt").asText())).isEqualTo(DEMO_VERIFIED_AT.toInstant());
        assertThat(demoDetail.path("status").asText()).isEqualTo("SETTLED");
        assertThat(demoDetail.path("expense").path("confirmedAmount").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(demoDetail.path("expense").path("releasedAmount").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(demoDetail.has("budgetTransactions")).isFalse();
        JsonNode normalDetail = data(get(DETAIL_PATH.formatted(normalTeamId, normalApplicationId), memberSession));
        assertThat(normalDetail.path("currency").asText()).isEqualTo("HKD");
        assertThat(normalDetail.path("expense").path("currency").asText()).isEqualTo("HKD");
        assertThat(normalDetail.path("snapshot").path("currency").asText()).isEqualTo("HKD");
        assertThat(normalDetail.path("snapshot").path("sourceUrl").asText()).isEqualTo(NORMAL_SOURCE_URL);
        assertThat(Instant.parse(normalDetail.path("snapshot").path("verifiedAt").asText()))
                .isEqualTo(NORMAL_VERIFIED_AT.toInstant());

        JsonNode demoPage = data(get(LIST_PATH.formatted(demoTeamId) + "?pageSize=1", memberSession));
        assertThat(demoPage.path("pageSize").asInt()).isEqualTo(1);
        assertThat(demoPage.path("page").asInt()).isEqualTo(1);
        assertThat(demoPage.path("totalItems").asLong()).isEqualTo(1);
        assertThat(demoPage.path("items").get(0).path("status").asText()).isEqualTo("SETTLED");

        JsonNode ownerPage = data(get(LIST_PATH.formatted(demoTeamId), ownerSession));
        assertThat(ownerPage.path("items").get(0).path("simulatedBusinessData").asBoolean()).isTrue();

        // 负责人范围仍返回审批结果与关联流水，标记不削减原有字段。
        JsonNode ownerDetail = data(get(DETAIL_PATH.formatted(demoTeamId, demoApplicationId), ownerSession));
        assertThat(ownerDetail.path("simulatedBusinessData").asBoolean()).isTrue();
        assertThat(ownerDetail.path("approvedAmount").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(ownerDetail.path("approvalRecords").get(0).path("action").asText()).isEqualTo("APPROVE");
        assertThat(ownerDetail.path("budgetTransactions")).hasSize(4);
        assertThat(ownerDetail.path("budgetTransactions").get(0).path("changeType").asText()).isEqualTo("OCCUPY");
    }

    private long insertSettledRecord(long team, long project, long offer, String sourceUrl, Timestamp verifiedAt, String currency) {
        long application = insert("compute_application", columns(
                "team_id", team, "project_id", project, "offer_id", offer,
                "applicant_account_id", memberId, "handler_account_id", memberId,
                "requested_amount", new BigDecimal("100.00"), "approved_amount", new BigDecimal("100.00"),
                "currency", currency, "rental_duration_hours", new BigDecimal("100.00"),
                "status", "SETTLED", "recorded_at", RECORDED_AT));
        insert("application_snapshot", columns(
                "application_id", application, "offer_id", offer, "platform_name", "标记对照平台",
                "gpu_model_name", "A100", "gpu_count", 1, "configuration", "16 vCPU",
                "rental_duration_hours", new BigDecimal("100.00"), "currency", currency,
                "billing_mode", "按卡时", "unit_price", new BigDecimal("1.00"),
                "fixed_fee", new BigDecimal("0.00"), "billing_quantity", new BigDecimal("100.0000"),
                "mandatory_fee", new BigDecimal("0.00"), "source_url", sourceUrl,
                "verified_at", verifiedAt, "requested_amount", new BigDecimal("100.00"), "revision", 1,
                "estimated_total_cost", new BigDecimal("100.00"), "recorded_at", RECORDED_AT));
        long expense = insert("expense", Map.of(
                "application_id", application, "registrar_account_id", memberId, "currency", currency,
                "actual_amount", new BigDecimal("75.00"), "status", "SETTLED",
                "confirmed_by_account_id", ownerId, "operation_no", "op-label-" + application,
                "confirmed_at", CONFIRMED_AT, "released_amount", new BigDecimal("25.00"),
                "recorded_at", RECORDED_AT));
        insert("expense_item", Map.of("expense_id", expense, "name", "算力", "amount", new BigDecimal("60.00")));
        insert("expense_item", Map.of("expense_id", expense, "name", "存储", "amount", new BigDecimal("15.00")));
        insert("expense_evidence", Map.of("expense_id", expense,
                "evidence_url", "https://marker.example/receipt", "recorded_at", RECORDED_AT));
        insertApproval(application);
        insertBudgetTransactions(application, expense, team, project);
        return application;
    }

    /**
     * 审批记录：批准金额 100，供演示对照核对同一条记录的审批结果未被标记替换。
     */
    private void insertApproval(long application) {
        insert("approval_record", Map.of(
                "application_id", application, "operation_no", "op-label-approve-" + application,
                "action", "APPROVE", "approver_account_id", ownerId, "owner_self_review", false,
                "approved_amount", new BigDecimal("100.00"), "recorded_at", RECORDED_AT));
    }

    /**
     * 预算流水：批准时占用 100、结算时释放 25，团队与项目各一条，供负责人详情回查关联流水。
     */
    private void insertBudgetTransactions(long application, long expense, long team, long project) {
        insert("budget_transaction", Map.of("operation_no", "op-label-approve-" + application,
                "team_id", team, "project_id", project, "compute_application_id", application,
                "budget_object", "TEAM", "change_type", "OCCUPY", "amount_before", 0, "amount_after", 100,
                "recorded_at", RECORDED_AT));
        insert("budget_transaction", Map.of("operation_no", "op-label-approve-" + application,
                "team_id", team, "project_id", project, "compute_application_id", application,
                "budget_object", "PROJECT", "change_type", "OCCUPY", "amount_before", 0, "amount_after", 100,
                "recorded_at", RECORDED_AT));
        insert("budget_transaction", Map.of("operation_no", "op-label-" + application + "-settle",
                "team_id", team, "project_id", project, "compute_application_id", application, "expense_id", expense,
                "budget_object", "TEAM", "change_type", "SETTLE", "amount_before", 100, "amount_after", 0,
                "recorded_at", CONFIRMED_AT));
        insert("budget_transaction", Map.of("operation_no", "op-label-" + application + "-settle",
                "team_id", team, "project_id", project, "compute_application_id", application, "expense_id", expense,
                "budget_object", "PROJECT", "change_type", "SETTLE", "amount_before", 100, "amount_after", 0,
                "recorded_at", CONFIRMED_AT));
    }

    /** 列数超过 {@code Map.of} 的十对上限时按写入顺序组装列值。 */
    private Map<String, Object> columns(Object... keyValues) {
        Map<String, Object> columns = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            columns.put((String) keyValues[i], keyValues[i + 1]);
        }
        return columns;
    }

    private long addMember(long team, String username, String session) throws Exception {
        HttpResponse<String> response = send(request("/api/v1/teams/" + team + "/members", session)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(Map.of("username", username)))));
        assertThat(response.statusCode()).isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("id").asLong();
    }

    private long insert(String table, Map<String, ?> columns) {
        return new SimpleJdbcInsert(jdbcTemplate).withTableName(table)
                .usingColumns(columns.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id").executeAndReturnKey(columns).longValue();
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
        assertThat(response.statusCode()).isEqualTo(200);
        return objectMapper.readTree(response.body()).path("data");
    }
}
