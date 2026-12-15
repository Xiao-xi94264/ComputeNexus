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
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 02 票验收：提交算力申请并保存方案和报价快照。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移。身份一律来自真实登录；团队、成员关系、
 * 方案与报价按既有票面允许的数据库准备方式写入测试库，提交走真实 HTTP，
 * 快照与无部分写入直接核对迁移后的表。预算占用提交前后不变也是本票验收项。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationSubmissionTest {

    private static final String PASSWORD = "ApplicationSubmission!2026";

    private static final String OWNER_A_USERNAME = "submit-owner-a";

    private static final String MEMBER_A1_USERNAME = "submit-member-a1";

    private static final String OWNER_B_USERNAME = "submit-owner-b";

    private static final String MEMBER_B1_USERNAME = "submit-member-b1";

    private static final String UNJOINED_USERNAME = "submit-unjoined";

    private static final String TEAM_A_NAME = "提交团队A";

    private static final String TEAM_B_NAME = "提交团队B";

    /**
     * 报价核验时间：按运行时刻派生，快照与详情响应都按它断言。
     *
     * <p>原先为固定日期，到期时间在票面完成后的某个日期之后即成为历史报价，使夹具与全量测试
     * 在未来某天必然转红；改为按运行时刻派生后夹具与运行日无关（04 票发现并修正）。
     */
    private static final LocalDateTime VERIFIED_AT = LocalDateTime.now().minusDays(1).withNano(0);

    /** 报价到期时间：晚于测试运行时刻，保证提交与重提时报价有效。 */
    private static final LocalDateTime EXPIRES_AT = LocalDateTime.now().plusDays(7).withNano(0);

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private Long ownerAId;

    private Long memberA1Id;

    private Long ownerBId;

    private Long teamAId;

    private Long teamBId;

    private Long projectA1Id;

    private Long projectB1Id;

    private Long offerId;

    /** 同批夹具内已生成的方案数，用于来源链接唯一后缀。 */
    private int offerSequence;

    @BeforeEach
    void prepareAccountsTeamsAndOffer() throws Exception {
        cleanTables();

        ownerAId = register(OWNER_A_USERNAME);
        memberA1Id = register(MEMBER_A1_USERNAME);
        ownerBId = register(OWNER_B_USERNAME);
        register(MEMBER_B1_USERNAME);
        register(UNJOINED_USERNAME);

        teamAId = newTeam(TEAM_A_NAME, ownerAId);
        teamBId = newTeam(TEAM_B_NAME, ownerBId);
        projectA1Id = newProject("提交项目A1", teamAId);
        projectB1Id = newProject("提交项目B1", teamBId);

        insertMembership(teamAId, memberA1Id);
        insertMembership(teamBId, accountId(MEMBER_B1_USERNAME));

        // 团队预算：团队固定币种 CNY，提交时申请金额的币种来源；占用从零开始。
        jdbcTemplate.update("""
                INSERT INTO team_budget (team_id, currency, total_budget)
                VALUES (?, 'CNY', 10000.00)
                """, teamAId);

        offerId = insertOfferWithQuote(new BigDecimal("9.50"), new BigDecimal("50.00"),
                new BigDecimal("20.00"), "CNY");
    }

    @AfterEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM application_snapshot");
        jdbcTemplate.update("DELETE FROM compute_application");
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
    void memberSubmitsApplicationWithSnapshotAndDetailKeepsSnapshotAfterQuoteUpdate() throws Exception {
        BigDecimal occupiedBefore = occupiedBudget();

        // 普通成员用有效报价提交本人申请：201，待审批，响应同时带方案和报价快照。
        HttpResponse<String> response = post(submissionPath(teamAId), submissionBody(projectA1Id, offerId,
                "1894.00", "24"), login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).as("提交应成功返回 201").isEqualTo(201);
        JsonNode data = dataOf(response);

        // 申请本体：待审批、申请人即当前登录账号、币种取团队固定币种。
        long applicationId = data.path("applicationId").asLong();
        assertThat(applicationId).isPositive();
        assertThat(data.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(data.path("teamId").asLong()).isEqualTo(teamAId);
        assertThat(data.path("projectId").asLong()).isEqualTo(projectA1Id);
        assertThat(data.path("projectName").asText()).isEqualTo("提交项目A1");
        assertThat(data.path("applicantAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(data.path("handlerAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(data.path("offerId").asLong()).isEqualTo(offerId);
        assertThat(data.path("requestedAmount").decimalValue()).isEqualByComparingTo("1894.00");
        assertThat(data.path("currency").asText()).isEqualTo("CNY");
        assertThat(data.path("rentalDurationHours").decimalValue()).isEqualByComparingTo("24.00");
        assertThat(data.path("approvedAmount").isMissingNode()).isTrue();
        assertThat(data.path("recordedAt").asText()).isNotBlank();

        // 方案和报价快照：保存提交时的方案配置、租用时长、来源、核验时间、计费明细与申请金额。
        JsonNode snapshot = data.path("snapshot");
        assertThat(snapshot.path("offerId").asLong()).isEqualTo(offerId);
        assertThat(snapshot.path("platformName").asText()).isEqualTo("提交平台");
        assertThat(snapshot.path("gpuModelName").asText()).isEqualTo("NVIDIA A100 80GB");
        assertThat(snapshot.path("gpuCount").asInt()).isEqualTo(8);
        assertThat(snapshot.path("configuration").asText()).isEqualTo("2 x 32 vCPU / 256GB");
        assertThat(snapshot.path("rentalDurationHours").decimalValue()).isEqualByComparingTo("24.00");
        assertThat(snapshot.path("currency").asText()).isEqualTo("CNY");
        assertThat(snapshot.path("billingMode").asText()).isEqualTo("PER_GPU_HOUR");
        assertThat(snapshot.path("unitPrice").decimalValue()).isEqualByComparingTo("9.50");
        assertThat(snapshot.path("fixedFee").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(snapshot.path("billingQuantity").decimalValue()).isEqualByComparingTo("8");
        assertThat(snapshot.path("mandatoryFee").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(snapshot.path("sourceUrl").asText())
                .isEqualTo("https://submit-platform.example/a100-8-1/quote");
        assertThat(Instant.parse(snapshot.path("verifiedAt").asText()))
                .isEqualTo(Timestamp.valueOf(VERIFIED_AT).toInstant());
        assertThat(snapshot.path("requestedAmount").decimalValue()).isEqualByComparingTo("1894.00");
        assertThat(snapshot.path("revision").asInt()).isEqualTo(1);
        // 估算结果与快照同源：9.50 × 8 卡 × 24 小时 + 固定 50.00 + 必收 20.00 = 1894.00。
        assertThat(snapshot.path("estimatedTotalCost").decimalValue()).isEqualByComparingTo("1894.00");
        assertThat(snapshot.path("knownCost").isMissingNode()).isTrue();
        assertThat(snapshot.path("pendingItems").isMissingNode()).isTrue();

        // 待审批申请与首版快照都落库。
        assertThat(countOf("compute_application")).isEqualTo(1);
        assertThat(countOf("application_snapshot")).isEqualTo(1);

        // 提交不占用预算：占用与提交前一致。
        assertThat(occupiedBudget()).isEqualByComparingTo(occupiedBefore);

        // ---- 验收项 2：更新方案配置及报价后，原申请详情仍返回提交时的快照 ----
        jdbcTemplate.update("""
                INSERT INTO reference_quote
                    (offer_id, source_url, currency, billing_mode, unit_price, fixed_fee,
                     billing_quantity, mandatory_fee, verified_at, expires_at)
                VALUES (?, 'https://submit-platform.example/a100-8-1/quote-v2', 'CNY', 'PER_GPU_HOUR',
                        8.00, 60.00, 8.0000, 30.00, ?, ?)
                """, offerId, Timestamp.valueOf(VERIFIED_AT.plusHours(1)), Timestamp.valueOf(EXPIRES_AT.plusHours(1)));
        jdbcTemplate.update("UPDATE offer SET configuration = ?, gpu_count = 4 WHERE id = ?",
                "4 x 16 vCPU / 128GB", offerId);

        JsonNode detail = detailData(applicationId, login(MEMBER_A1_USERNAME));
        assertThat(detail.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        JsonNode detailSnapshot = detail.path("snapshot");
        assertThat(detailSnapshot.path("platformName").asText()).isEqualTo("提交平台");
        assertThat(detailSnapshot.path("gpuModelName").asText()).isEqualTo("NVIDIA A100 80GB");
        assertThat(detailSnapshot.path("gpuCount").asInt()).isEqualTo(8);
        assertThat(detailSnapshot.path("configuration").asText()).isEqualTo("2 x 32 vCPU / 256GB");
        assertThat(detailSnapshot.path("billingMode").asText()).isEqualTo("PER_GPU_HOUR");
        assertThat(detailSnapshot.path("unitPrice").decimalValue()).isEqualByComparingTo("9.50");
        assertThat(detailSnapshot.path("fixedFee").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(detailSnapshot.path("billingQuantity").decimalValue()).isEqualByComparingTo("8");
        assertThat(detailSnapshot.path("mandatoryFee").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(detailSnapshot.path("sourceUrl").asText())
                .isEqualTo("https://submit-platform.example/a100-8-1/quote");
        assertThat(Instant.parse(detailSnapshot.path("verifiedAt").asText()))
                .isEqualTo(Timestamp.valueOf(VERIFIED_AT).toInstant());
        assertThat(detailSnapshot.path("requestedAmount").decimalValue()).isEqualByComparingTo("1894.00");
        assertThat(detailSnapshot.path("revision").asInt()).isEqualTo(1);
        assertThat(detailSnapshot.path("estimatedTotalCost").decimalValue()).isEqualByComparingTo("1894.00");
        assertThat(detail.path("requestedAmount").decimalValue()).isEqualByComparingTo("1894.00");

        // 所属团队负责人读取同一详情，快照一致。
        JsonNode ownerDetail = detailData(applicationId, login(OWNER_A_USERNAME));
        assertThat(ownerDetail.path("snapshot").path("verifiedAt").asText())
                .isEqualTo(detailSnapshot.path("verifiedAt").asText());
    }

    @Test
    void rejectsOutsideIdentityCrossTeamProjectAndMissingBudgetWithoutPartialWrite() throws Exception {
        String memberSession = login(MEMBER_A1_USERNAME);

        // 未登录：先按未登录拒绝，不读取任何输入以外的状态。
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, offerId, "100.00", "24"), null),
                401, "AUTH_REQUIRED");

        // 已登录但没有该团队身份：个人用户与其他团队负责人都不能提交。
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, offerId, "100.00", "24"),
                login(UNJOINED_USERNAME)), 403, "FORBIDDEN");
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, offerId, "100.00", "24"),
                login(OWNER_B_USERNAME)), 403, "FORBIDDEN");

        // 跨团队项目：项目存在但不属于路径上的团队，按不可见返回项目不存在。
        assertError(post(submissionPath(teamAId), submissionBody(projectB1Id, offerId, "100.00", "24"),
                memberSession), 404, "PROJECT_NOT_FOUND");
        assertThat(countOf("compute_application")).isZero();
        assertThat(countOf("application_snapshot")).isZero();

        // 团队尚未配置预算：申请金额币种没有来源，拒绝提交。
        jdbcTemplate.update("DELETE FROM team_budget WHERE team_id = ?", teamAId);
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, offerId, "100.00", "24"),
                memberSession), 404, "BUDGET_NOT_FOUND");
        assertThat(countOf("compute_application")).isZero();
        assertThat(countOf("application_snapshot")).isZero();

        // 团队不存在。
        assertError(post(submissionPath(999_999L), submissionBody(projectA1Id, offerId, "100.00", "24"),
                memberSession), 404, "TEAM_NOT_FOUND");
    }

    @Test
    void teamOwnerCanSubmitOwnApplication() throws Exception {
        HttpResponse<String> response = post(submissionPath(teamAId),
                submissionBody(projectA1Id, offerId, "500.00", "12"), login(OWNER_A_USERNAME));
        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode data = dataOf(response);
        assertThat(data.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(data.path("applicantAccountId").asLong()).isEqualTo(ownerAId);
        assertThat(data.path("handlerAccountId").asLong()).isEqualTo(ownerAId);
    }

    @Test
    void rejectsInvalidQuoteWithoutPartialWrite() throws Exception {
        String memberSession = login(MEMBER_A1_USERNAME);

        // 方案尚无报价：待核验，不能作为提交依据。
        jdbcTemplate.update("DELETE FROM reference_quote WHERE offer_id = ?", offerId);
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, offerId, "100.00", "24"),
                memberSession), 409, "QUOTE_UPDATE_REQUIRED");
        assertThat(countOf("compute_application")).isZero();
        assertThat(countOf("application_snapshot")).isZero();

        // 报价已过期：核验时间已超过到期时间，同样要求更新报价。
        long expiredOffer = insertOfferWithQuote(new BigDecimal("9.50"), new BigDecimal("50.00"),
                new BigDecimal("20.00"), "CNY");
        jdbcTemplate.update("UPDATE reference_quote SET verified_at = ?, expires_at = ? WHERE offer_id = ?",
                Timestamp.valueOf(VERIFIED_AT.minusHours(48)), Timestamp.valueOf(VERIFIED_AT.minusHours(24)),
                expiredOffer);
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, expiredOffer, "100.00", "24"),
                memberSession), 409, "QUOTE_UPDATE_REQUIRED");
        assertThat(countOf("compute_application")).isZero();
        assertThat(countOf("application_snapshot")).isZero();

        // 报价币种与团队预算固定币种不一致：拒绝提交，申请与快照都不写入。
        long nonCnyOffer = insertOfferWithQuote(new BigDecimal("9.50"), new BigDecimal("50.00"),
                new BigDecimal("20.00"), "HKD");
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, nonCnyOffer, "100.00", "24"),
                memberSession), 404, "OFFER_NOT_FOUND");
        assertThat(countOf("compute_application")).isZero();
        assertThat(countOf("application_snapshot")).isZero();

        // 方案不存在。
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, 999_999L, "100.00", "24"),
                memberSession), 404, "OFFER_NOT_FOUND");
        assertThat(countOf("compute_application")).isZero();
    }

    @Test
    void storesKnownCostAndPendingItemsWhenCostsIncomplete() throws Exception {
        // 报价缺必收项：费用不全，快照保存已知费用与待确认项，申请金额照常保存。
        long incompleteOffer = insertOfferWithQuote(new BigDecimal("9.50"), new BigDecimal("50.00"),
                null, "CNY");
        HttpResponse<String> response = post(submissionPath(teamAId),
                submissionBody(projectA1Id, incompleteOffer, "1874.00", "24"), login(MEMBER_A1_USERNAME));
        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode snapshot = dataOf(response).path("snapshot");
        assertThat(snapshot.path("estimatedTotalCost").isMissingNode()).isTrue();
        // 已知费用只含能计算的部分：9.50 × 8 卡 × 24 小时 + 固定 50.00 = 1874.00。
        assertThat(snapshot.path("knownCost").decimalValue()).isEqualByComparingTo("1874.00");
        assertThat(snapshot.path("pendingItems").toString()).contains("必收项");
        assertThat(snapshot.path("requestedAmount").decimalValue()).isEqualByComparingTo("1874.00");
        assertThat(dataOf(response).path("requestedAmount").decimalValue()).isEqualByComparingTo("1874.00");

        // 计费方式无法识别：进入待确认项，不抛错。
        long unknownModeOffer = insertOfferWithQuote(new BigDecimal("9.50"), new BigDecimal("50.00"),
                new BigDecimal("20.00"), "CNY");
        jdbcTemplate.update("UPDATE reference_quote SET billing_mode = 'UNKNOWN_MODE' WHERE offer_id = ?",
                unknownModeOffer);
        HttpResponse<String> unknownMode = post(submissionPath(teamAId),
                submissionBody(projectA1Id, unknownModeOffer, "100.00", "24"), login(MEMBER_A1_USERNAME));
        assertThat(unknownMode.statusCode()).isEqualTo(201);
        JsonNode unknownSnapshot = dataOf(unknownMode).path("snapshot");
        assertThat(unknownSnapshot.path("pendingItems").toString()).contains("计费方式");
    }

    @Test
    void rejectsInvalidAmountAndDurationWithoutPartialWrite() throws Exception {
        String memberSession = login(MEMBER_A1_USERNAME);

        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, offerId, "-1.00", "24"),
                memberSession), 422, "INVALID_INPUT");
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, offerId, "100.999", "24"),
                memberSession), 422, "INVALID_INPUT");
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, offerId, null, "24"),
                memberSession), 422, "INVALID_INPUT");
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, offerId, "100.00", "0"),
                memberSession), 422, "INVALID_INPUT");
        assertError(post(submissionPath(teamAId), submissionBody(projectA1Id, offerId, "100.00", "abc"),
                memberSession), 422, "INVALID_INPUT");
        assertError(post(submissionPath(teamAId), submissionBody(null, offerId, "100.00", "24"),
                memberSession), 422, "INVALID_INPUT");
        // 路径上的团队编号非法：与请求体字段同一口径。
        assertError(post("/api/v1/teams/abc/applications",
                submissionBody(projectA1Id, offerId, "100.00", "24"), memberSession), 422, "INVALID_INPUT");
        // 请求体缺失：同样按 422 INVALID_INPUT 返回，不出现容器默认错误页。
        assertError(post(submissionPath(teamAId), "", memberSession), 422, "INVALID_INPUT");

        assertThat(countOf("compute_application")).isZero();
        assertThat(countOf("application_snapshot")).isZero();
    }

    // ---- 夹具 ----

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
     * 平台、型号与方案来源链接带自增序号，避免同批多个方案撞来源链接唯一约束。
     */
    private long insertOfferWithQuote(BigDecimal unitPrice, BigDecimal fixedFee, BigDecimal mandatoryFee,
                                      String currency) {
        int seq = ++offerSequence;
        String platformSource = "https://submit-platform.example/seq-" + seq;
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('提交平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/submit-a100-" + seq;
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://submit-platform.example/a100-8-" + seq;
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, 'https://submit-platform.example/a100-8/order',
                        'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId, offerSource);
        long offer = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class, offerSource);
        jdbcTemplate.update("""
                INSERT INTO reference_quote
                    (offer_id, source_url, currency, billing_mode, unit_price, fixed_fee,
                     billing_quantity, mandatory_fee, verified_at, expires_at)
                VALUES (?, ?, ?, 'PER_GPU_HOUR',
                        ?, ?, 8.0000, ?, ?, ?)
                """, offer, offerSource + "/quote", currency, unitPrice, fixedFee, mandatoryFee,
                Timestamp.valueOf(VERIFIED_AT), Timestamp.valueOf(EXPIRES_AT));
        return offer;
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    private BigDecimal occupiedBudget() {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM team_budget WHERE team_id = ?", BigDecimal.class, teamAId);
    }

    private long countOf(String table) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return count == null ? 0L : count;
    }

    // ---- HTTP ----

    private String submissionPath(long teamId) {
        return "/api/v1/teams/" + teamId + "/applications";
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
