package com.computenexus.budget;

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
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 05 票验收：并发审批竞争共享额度时按最新两级余额处理。
 *
 * <p>真实内嵌容器 + 真实 H2 + Flyway 迁移 + 真实登录（复用 {@link AccountSessionFixture}）。
 * 待审批申请由 compute-applications/02 票的真实提交入口准备，快照与报价快照随提交落库；
 * 批准走真实 HTTP，两个请求在各自独立的数据库事务中执行。
 *
 * <p>两笔请求用 {@link CyclicBarrier} 同步起跑，不靠固定等待时间制造先后：两笔分别在各自
 * 事务内锁定团队预算行，后到者在团队锁上等待前一笔提交，随后按提交后的最新余额判断。
 * 期望恰好一笔批准成功，另一笔返回 409 {@code INSUFFICIENT_BUDGET} 并保持待审批
 * （团队预算规格第 2 节「两笔审批争用同一预算」、第 6 节场景 2，ADR 0016–0017）。
 *
 * <p>两个场景分别定位拦截点：不同项目竞争同一团队余额，成功的一笔占用后团队余额不足；
 * 同一项目在团队余额仍充足时竞争项目上限，拦截点在项目剩余额度。两个场景都核对批准金额、
 * 两级占用、审批记录与同一操作编号的两条流水只属于成功的那一笔。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConcurrentBudgetApprovalTest {

    private static final String OWNER_USERNAME = "concurrent-budget-owner";

    private static final String FIRST_MEMBER_USERNAME = "concurrent-budget-member-1";

    private static final String SECOND_MEMBER_USERNAME = "concurrent-budget-member-2";

    private static final String TEAM_NAME = "并发审批团队";

    /** 每笔申请金额：两笔合计 3788.00，夹具按场景决定共享额度是否够用。 */
    private static final String REQUESTED_AMOUNT = "1894.00";

    private static final String RENTAL_DURATION_HOURS = "24";

    private static final long CONCURRENT_TIMEOUT_SECONDS = 30;

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private AccountSessionFixture sessions;

    private Long ownerId;

    private Long firstMemberId;

    private Long secondMemberId;

    private Long teamId;

    private Long firstProjectId;

    private Long secondProjectId;

    private Long offerId;

    @BeforeEach
    void prepareAccountsTeamAndOffer() throws Exception {
        cleanTables();
        sessions = new AccountSessionFixture(port, objectMapper);

        ownerId = sessions.register(OWNER_USERNAME);
        firstMemberId = sessions.register(FIRST_MEMBER_USERNAME);
        secondMemberId = sessions.register(SECOND_MEMBER_USERNAME);

        teamId = newTeam(TEAM_NAME, ownerId);
        firstProjectId = newProject("并发审批项目一", teamId);
        secondProjectId = newProject("并发审批项目二", teamId);
        insertMembership(teamId, firstMemberId);
        insertMembership(teamId, secondMemberId);

        offerId = insertOfferWithQuote(new BigDecimal("9.50"), new BigDecimal("50.00"),
                new BigDecimal("20.00"), "CNY");
    }

    @AfterEach
    void cleanTables() {
        // 预算流水同时引用团队、项目与算力申请，必须早于被引用表删除。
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
    void concurrentApprovalsForDifferentProjectsOnlyOneOccupiesSharedTeamBudget() throws Exception {
        // 团队总预算 3000.00：每笔 1894.00 单独足够，两笔合计 3788.00 超出共享额度。
        // 两个项目上限各 5000.00，各自足以容纳本项目的申请，争用只落在团队余额上。
        insertTeamBudget("3000.00");
        insertProjectBudget(firstProjectId, "5000.00");
        insertProjectBudget(secondProjectId, "5000.00");

        long firstApplicationId = submitPendingApplication(firstProjectId, FIRST_MEMBER_USERNAME);
        long secondApplicationId = submitPendingApplication(secondProjectId, SECOND_MEMBER_USERNAME);

        Map<Long, HttpResponse<String>> results = approveBothAtOnce(firstApplicationId, secondApplicationId);
        long winnerId = applicationIdWithStatus(results, 200);
        long loserId = applicationIdWithStatus(results, 409);

        // 成功的一笔占用后团队可用余额只剩 1106.00，第二笔按最新余额被团队额度拦截。
        assertError(results.get(loserId), 409, "INSUFFICIENT_BUDGET");
        assertThat(messageOf(results.get(loserId))).contains("团队");

        // 恰好一笔成功：批准金额等于申请金额，另一笔仍待审批且未产生批准金额。
        JsonNode winnerData = dataOf(results.get(winnerId));
        assertThat(winnerData.path("approvedAmount").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(winnerData.path("application").path("status").asText()).isEqualTo("APPROVED");
        assertThat(statusOf(winnerId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(winnerId)).isEqualByComparingTo(REQUESTED_AMOUNT);

        assertThat(statusOf(loserId)).isEqualTo("PENDING_APPROVAL");
        assertThat(approvedAmountOf(loserId)).isNull();

        // 两级占用只增加成功的一笔：团队只记一次，成功项目记本次金额，失败项目仍为 0。
        assertThat(teamOccupiedBudget(teamId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget(projectOf(winnerId))).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget(projectOf(loserId))).isEqualByComparingTo("0.00");

        // 走正式查询入口复核：负责人看到的团队可用预算只扣掉成功的一笔。
        JsonNode teamBudget = getData("/api/v1/teams/" + teamId + "/budget", sessions.login(OWNER_USERNAME));
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("1106.00");

        // 审批记录只属于成功请求；失败请求没有记录。
        assertApprovalRecordBelongsToOwner(winnerId);
        assertThat(approvalRecordCountOf(loserId)).isZero();

        // 两条流水共用成功请求的操作编号，且都不指向失败请求。
        assertPairedOccupationBelongsTo(winnerId);
        assertThat(budgetTransactionsOf(loserId)).isEmpty();
        assertThat(countOf("budget_transaction")).isEqualTo(2);
    }

    @Test
    void concurrentApprovalsInSameProjectOnlyOneOccupiesProjectLimit() throws Exception {
        // 团队总预算 10000.00 足以容纳两笔（3788.00），项目上限 3000.00 只够一笔。
        insertTeamBudget("10000.00");
        insertProjectBudget(firstProjectId, "3000.00");

        long firstApplicationId = submitPendingApplication(firstProjectId, FIRST_MEMBER_USERNAME);
        long secondApplicationId = submitPendingApplication(firstProjectId, SECOND_MEMBER_USERNAME);

        Map<Long, HttpResponse<String>> results = approveBothAtOnce(firstApplicationId, secondApplicationId);
        long winnerId = applicationIdWithStatus(results, 200);
        long loserId = applicationIdWithStatus(results, 409);

        // 团队余额扣掉成功的一笔后仍有 8106.00，第二笔只会在项目剩余额度上被拦截。
        assertError(results.get(loserId), 409, "INSUFFICIENT_BUDGET");
        assertThat(messageOf(results.get(loserId))).contains("项目");

        assertThat(statusOf(winnerId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(winnerId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(statusOf(loserId)).isEqualTo("PENDING_APPROVAL");
        assertThat(approvedAmountOf(loserId)).isNull();

        // 团队与项目各只记入成功的一笔：失败请求没有新增任何占用。
        assertThat(teamOccupiedBudget(teamId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget(firstProjectId)).isEqualByComparingTo(REQUESTED_AMOUNT);

        JsonNode projectBudget = getData("/api/v1/teams/" + teamId + "/projects/" + firstProjectId
                + "/budget", sessions.login(OWNER_USERNAME));
        assertThat(projectBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectBudget.path("remainingLimit").decimalValue()).isEqualByComparingTo("1106.00");

        assertApprovalRecordBelongsToOwner(winnerId);
        assertThat(approvalRecordCountOf(loserId)).isZero();
        assertPairedOccupationBelongsTo(winnerId);
        assertThat(budgetTransactionsOf(loserId)).isEmpty();
        assertThat(countOf("budget_transaction")).isEqualTo(2);
    }

    // ---- 并发执行 ----

    /**
     * 把两笔批准请求放到同一起跑线上：两笔都就绪后才同时发出，各自在服务器端开启独立事务。
     *
     * <p>不使用 sleep 等固定等待：先后由数据库行锁决定，测试只观察最终结果与库内数据。
     * 返回值保留提交顺序，失败时能定位是哪一笔请求。
     */
    private Map<Long, HttpResponse<String>> approveBothAtOnce(long firstApplicationId, long secondApplicationId)
            throws Exception {
        String ownerSession = sessions.login(OWNER_USERNAME);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CyclicBarrier startLine = new CyclicBarrier(2);
        try {
            Future<HttpResponse<String>> first = executor.submit(
                    () -> approveAfterStartLine(startLine, firstApplicationId, ownerSession));
            Future<HttpResponse<String>> second = executor.submit(
                    () -> approveAfterStartLine(startLine, secondApplicationId, ownerSession));

            Map<Long, HttpResponse<String>> results = new LinkedHashMap<>();
            results.put(firstApplicationId, first.get(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            results.put(secondApplicationId, second.get(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private HttpResponse<String> approveAfterStartLine(CyclicBarrier startLine, long applicationId,
                                                       String sessionId) throws Exception {
        startLine.await(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        return post(decisionPath(applicationId), decisionBody("APPROVE"), sessionId);
    }

    /** 按响应状态取申请编号：并发下谁先成功由数据库锁决定，断言不预设赢家。 */
    private long applicationIdWithStatus(Map<Long, HttpResponse<String>> results, int statusCode) {
        List<Long> matched = results.entrySet().stream()
                .filter(entry -> entry.getValue().statusCode() == statusCode)
                .map(Map.Entry::getKey)
                .toList();
        assertThat(matched).as("应恰好有一笔返回 %d", statusCode).hasSize(1);
        return matched.get(0);
    }

    // ---- 夹具 ----

    /** 用 compute-applications/02 票的真实提交入口准备一笔待审批申请，返回申请编号。 */
    private long submitPendingApplication(long projectId, String applicantUsername) throws Exception {
        HttpResponse<String> response = post("/api/v1/teams/" + teamId + "/applications",
                submissionBody(projectId, REQUESTED_AMOUNT, RENTAL_DURATION_HOURS),
                sessions.login(applicantUsername));
        assertThat(response.statusCode()).as("提交夹具应成功返回 201").isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
    }

    private void insertTeamBudget(String totalBudget) {
        jdbcTemplate.update("""
                INSERT INTO team_budget (team_id, currency, total_budget)
                VALUES (?, 'CNY', ?)
                """, teamId, new BigDecimal(totalBudget));
    }

    private void insertProjectBudget(long projectId, String projectLimit) {
        jdbcTemplate.update("""
                INSERT INTO project_budget (team_id, project_id, project_limit)
                VALUES (?, ?, ?)
                """, teamId, projectId, new BigDecimal(projectLimit));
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
     * 写入一条按卡计费的完整有效报价（含固定费用与必收项），返回方案编号。
     *
     * <p>到期时间留足余量：并发验收不依赖报价时效，报价重核（compute-applications/06）只在
     * 有效报价上通过，两笔申请都必须先过这一关才进入预算校验。
     */
    private long insertOfferWithQuote(BigDecimal unitPrice, BigDecimal fixedFee, BigDecimal mandatoryFee,
                                     String currency) {
        String platformSource = "https://concurrent-platform.example/quote-source";
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('并发审批平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/concurrent-a100-80gb";
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://concurrent-platform.example/a100-8";
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, 'https://concurrent-platform.example/a100-8/order',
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
                VALUES (?, ?, ?, 'PER_GPU_HOUR',
                        ?, ?, 8.0000, ?, ?, ?)
                """, offer, offerSource + "/quote", currency, unitPrice, fixedFee, mandatoryFee,
                Timestamp.valueOf(verifiedAt), Timestamp.valueOf(expiresAt));
        return offer;
    }

    // ---- 数据库核对 ----

    private String statusOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM compute_application WHERE id = ?", String.class, applicationId);
    }

    private BigDecimal approvedAmountOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT approved_amount FROM compute_application WHERE id = ?", BigDecimal.class, applicationId);
    }

    private long projectOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT project_id FROM compute_application WHERE id = ?", Long.class, applicationId);
    }

    private BigDecimal teamOccupiedBudget(long teamId) {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM team_budget WHERE team_id = ?", BigDecimal.class, teamId);
    }

    private BigDecimal projectOccupiedBudget(long projectId) {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM project_budget WHERE team_id = ? AND project_id = ?",
                BigDecimal.class, teamId, projectId);
    }

    private long approvalRecordCountOf(long applicationId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM approval_record WHERE application_id = ?", Long.class, applicationId);
        return count == null ? 0L : count;
    }

    /** 核对成功请求的审批记录：批准动作、审批人为团队负责人、批准金额与申请金额一致、非自审。 */
    private void assertApprovalRecordBelongsToOwner(long applicationId) {
        assertThat(approvalRecordCountOf(applicationId)).isEqualTo(1);
        Map<String, Object> record = jdbcTemplate.queryForMap(
                "SELECT operation_no, action, approver_account_id, owner_self_review, approved_amount "
                        + "FROM approval_record WHERE application_id = ?", applicationId);
        assertThat(record.get("operation_no")).isNotNull();
        assertThat(record.get("action")).isEqualTo("APPROVE");
        assertThat(((Number) record.get("approver_account_id")).longValue()).isEqualTo(ownerId);
        assertThat(record.get("owner_self_review")).isEqualTo(false);
        assertThat(new BigDecimal(record.get("approved_amount").toString()))
                .isEqualByComparingTo(REQUESTED_AMOUNT);
    }

    private List<Map<String, Object>> budgetTransactionsOf(long applicationId) {
        return jdbcTemplate.queryForList("""
                SELECT operation_no, team_id, project_id, compute_application_id, budget_object,
                       change_type, amount_before, amount_after, recorded_at
                FROM budget_transaction
                WHERE compute_application_id = ?
                """, applicationId);
    }

    /**
     * 核对成功请求的两级占用流水：同一操作编号、团队与项目各一条、金额与前后值可复核，
     * 且操作编号与该申请唯一一条审批记录一致。
     */
    private void assertPairedOccupationBelongsTo(long applicationId) {
        String recordOperationNumber = jdbcTemplate.queryForObject(
                "SELECT operation_no FROM approval_record WHERE application_id = ?",
                String.class, applicationId);

        List<Map<String, Object>> transactions = budgetTransactionsOf(applicationId);
        assertThat(transactions).hasSize(2);
        assertThat(transactions).extracting(row -> row.get("budget_object"))
                .containsExactlyInAnyOrder("TEAM", "PROJECT");
        for (Map<String, Object> transaction : transactions) {
            assertThat(transaction.get("operation_no")).isEqualTo(recordOperationNumber);
            assertThat(transaction.get("change_type")).isEqualTo("OCCUPY");
            assertThat(transaction.get("team_id")).isEqualTo(teamId);
            assertThat(transaction.get("compute_application_id")).isEqualTo(applicationId);
            assertThat(new BigDecimal(transaction.get("amount_before").toString()))
                    .isEqualByComparingTo("0.00");
            assertThat(new BigDecimal(transaction.get("amount_after").toString()))
                    .isEqualByComparingTo(REQUESTED_AMOUNT);
            assertThat(transaction.get("recorded_at")).isNotNull();
        }
    }

    private long countOf(String table) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return count == null ? 0L : count;
    }

    // ---- HTTP ----

    private String decisionPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/decisions";
    }

    private String submissionBody(long projectId, String requestedAmount, String durationHours)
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

    private JsonNode getData(String path, String sessionId) throws Exception {
        HttpResponse<String> response = get(path, sessionId);
        assertThat(response.statusCode()).as("查询 %s 应成功", path).isEqualTo(200);
        return dataOf(response);
    }

    private HttpResponse<String> post(String path, String jsonBody, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(sessions.url(path)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(sessions.url(path))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
