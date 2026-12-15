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
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 06 票验收：审批时识别报价已到期、已变化或最新预计总费用超过申请金额。
 *
 * <p>真实内嵌容器 + 真实 H2 + Flyway + 真实登录，全部经 HTTP 驱动：待审批申请由 02 票的提交
 * 入口产生，报价到期由改写库内 {@code expires_at} 制造，涨价由给同一方案追加一条更晚核验的
 * 报价制造，退回与重提走 04 票的真实入口。拒绝时直接核对 {@code compute_application}、
 * {@code approval_record}、{@code budget_transaction} 与两级 {@code occupied_budget}，
 * 确认申请仍待审批且没有任何部分写入（规格 2.1、ADR 0016–0019）。
 *
 * <p>到期判定沿用原报价保存的到期时间：对应用例把平台有效期改成 1 小时而保留报价原到期时间，
 * 若按当前平台有效期重算旧报价会误判到期，按保存值则仍有效（规格复核清单「平台有效期调整
 * 只用于随后登记的报价」）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationQuoteRecheckTest {

    private static final String PASSWORD = "ApplicationQuoteRecheck!2026";

    private static final String OWNER_USERNAME = "recheck-owner";

    private static final String MEMBER_USERNAME = "recheck-member";

    private static final String TEAM_NAME = "报价核对团队";

    private static final String PROJECT_NAME = "报价核对项目";

    /** 首版报价下的预计总费用：9.50 × 8 × 24 + 50.00 + 20.00。 */
    private static final String REQUESTED_AMOUNT = "1894.00";

    private static final String RENTAL_DURATION_HOURS = "24";

    /** 涨价后报价按快照卡数 8 的预计总费用：12.00 × 8 × 24 + 50.00 + 20.00。 */
    private static final String RAISED_TOTAL_COST = "2374.00";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private Long teamId;

    private Long projectId;

    private Long offerId;

    @BeforeEach
    void prepareAccountsTeamProjectAndOffer() throws Exception {
        cleanTables();

        Long ownerId = register(OWNER_USERNAME);
        Long memberId = register(MEMBER_USERNAME);
        teamId = newTeam(TEAM_NAME, ownerId);
        projectId = newProject(PROJECT_NAME, teamId);
        insertMembership(teamId, memberId);

        // 两级预算都足以批准 1894.00；额度不足的用例在测试内改写上限。
        jdbcTemplate.update("""
                INSERT INTO team_budget (team_id, currency, total_budget)
                VALUES (?, 'CNY', 10000.00)
                """, teamId);
        jdbcTemplate.update("""
                INSERT INTO project_budget (team_id, project_id, project_limit)
                VALUES (?, ?, 5000.00)
                """, teamId, projectId);

        offerId = newOfferWithQuote(new BigDecimal("9.50"), new BigDecimal("50.00"),
                new BigDecimal("20.00"), LocalDateTime.now().minusHours(1), LocalDateTime.now().plusDays(7));
    }

    @AfterEach
    void cleanTables() {
        // 预算流水先删：它同时引用团队、项目与算力申请，必须早于被引用表。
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
    void expiredSnapshotQuoteRefusesApprovalAndKeepsApplicationPending() throws Exception {
        long applicationId = submitPendingApplication(REQUESTED_AMOUNT);
        expireStoredQuote(offerId);

        HttpResponse<String> response = approve(applicationId);

        // 原报价已到期：返回更新报价和申请金额的提示（规格 2.1）。
        assertError(response, 409, "QUOTE_UPDATE_REQUIRED");
        assertThat(messageOf(response)).contains("报价");

        // 申请保持待审批，批准金额、审批记录、预算占用与流水均无新增。
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(approvedAmountOf(applicationId)).isNull();
        assertThat(countOf("approval_record")).isZero();
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");

        // 详情仍是待审批，快照保持提交时那一版，审批记录为空。
        JsonNode detail = detailData(applicationId, login(MEMBER_USERNAME));
        assertThat(detail.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(detail.path("approvedAmount").isMissingNode() || detail.path("approvedAmount").isNull())
                .isTrue();
        assertThat(detail.path("snapshot").path("revision").asInt()).isEqualTo(1);
        assertThat(detail.path("approvalRecords")).isEmpty();
    }

    @Test
    void higherLatestQuoteTotalRefusesApprovalAndWritesNothing() throws Exception {
        long applicationId = submitPendingApplication(REQUESTED_AMOUNT);

        // 同一方案追加一条更晚核验的有效报价：预计总费用 2374.00 超过申请金额 1894.00。
        insertQuote(offerId, new BigDecimal("12.00"), new BigDecimal("50.00"), new BigDecimal("20.00"),
                LocalDateTime.now().minusMinutes(10), LocalDateTime.now().plusDays(7));

        HttpResponse<String> response = approve(applicationId);

        assertError(response, 409, "QUOTE_UPDATE_REQUIRED");
        assertThat(messageOf(response)).contains("预计总费用");

        assertNoWrite(applicationId);
    }

    @Test
    void latestQuoteCurrencyChangeRefusesApproval() throws Exception {
        long applicationId = submitPendingApplication(REQUESTED_AMOUNT);

        // 最新报价换成 HKD：数值上 192.00 低于申请金额 1894.00，但币种不同、金额不可比，
        // 因此按报价已变化处理，不做换算比较（规格 2.1、ADR 0010）。
        insertQuote(offerId, "HKD", new BigDecimal("1.00"), BigDecimal.ZERO, BigDecimal.ZERO,
                LocalDateTime.now().minusMinutes(10), LocalDateTime.now().plusDays(7));

        HttpResponse<String> response = approve(applicationId);

        assertError(response, 409, "QUOTE_UPDATE_REQUIRED");
        assertThat(messageOf(response)).contains("币种");
        assertNoWrite(applicationId);
    }

    @Test
    void approvalUsesSnapshottedCardCountWhenOfferConfigurationChanges() throws Exception {
        long applicationId = submitPendingApplication(REQUESTED_AMOUNT);

        // 提交后方案卡数被改成 4，同时登记单价 16.00 的新报价：
        // 按快照的 8 卡估算为 3142.00，超过申请金额；按改动后的 4 卡只有 1606.00。
        jdbcTemplate.update("UPDATE offer SET gpu_count = 4 WHERE id = ?", offerId);
        insertQuote(offerId, new BigDecimal("16.00"), new BigDecimal("50.00"), new BigDecimal("20.00"),
                LocalDateTime.now().minusMinutes(10), LocalDateTime.now().plusDays(7));

        HttpResponse<String> response = approve(applicationId);

        // 报价比较针对申请人当时的配置（快照卡数），因此仍按涨价拒绝。
        assertError(response, 409, "QUOTE_UPDATE_REQUIRED");
        assertThat(messageOf(response)).contains("预计总费用");
        assertNoWrite(applicationId);
    }

    @Test
    void approvalKeepsStoredQuoteExpiryInsteadOfRecomputingPlatformWindow() throws Exception {
        long applicationId = submitPendingApplication(REQUESTED_AMOUNT);

        // 平台有效期改为 1 小时：按当前配置从核验时间重算会把这条旧报价判成到期，
        // 但报价保存的到期时间是 7 日后，因此它仍是有效报价。
        jdbcTemplate.update("UPDATE platform SET quote_validity_hours = 1 WHERE id = ?", platformIdOf(offerId));

        HttpResponse<String> response = approve(applicationId);

        // 正常批准：批准金额等于申请金额，两级占用各一次，流水两条（规格 2.1、ADR 0016–0017）。
        assertThat(response.statusCode()).as("按保存的到期时间判定，批准应成功").isEqualTo(200);
        JsonNode data = dataOf(response);
        assertThat(data.path("approvedAmount").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(data.path("application").path("status").asText()).isEqualTo("APPROVED");

        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
    }

    @Test
    void expiredQuoteIsFixedByReturnAndResubmissionWithNewSnapshot() throws Exception {
        long applicationId = submitPendingApplication(REQUESTED_AMOUNT);

        // 普通退回：申请转待修改并记录原因，报价提示不改变申请状态（规格 2.1）。
        HttpResponse<String> returned = post(decisionPath(applicationId),
                decisionBody("RETURN", "报价已到期，请更新后重提"), login(OWNER_USERNAME));
        assertThat(returned.statusCode()).as("退回应成功返回 200").isEqualTo(200);
        assertThat(dataOf(returned).path("application").path("status").asText()).isEqualTo("PENDING_REVISION");
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(countOf("budget_transaction")).isZero();

        HttpResponse<String> resubmitted = resubmitWithRaisedQuote(applicationId);

        // 原编号回到待审批，新增第二版快照；申请金额提高到 2500.00，首版快照保留原值。
        JsonNode resubmission = dataOf(resubmitted);
        assertThat(resubmission.path("applicationId").asLong()).isEqualTo(applicationId);
        assertThat(resubmission.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(resubmission.path("requestedAmount").decimalValue()).isEqualByComparingTo("2500.00");
        assertThat(resubmission.path("snapshot").path("revision").asInt()).isEqualTo(2);
        assertThat(resubmission.path("snapshot").path("gpuCount").asInt()).isEqualTo(8);
        assertThat(resubmission.path("snapshot").path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(RAISED_TOTAL_COST);
        assertThat(countOf("application_snapshot")).isEqualTo(2);
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
    }

    @Test
    void resubmittedApplicationRechecksBudgetBeforeApproval() throws Exception {
        long applicationId = expiredApplicationReturnedAndResubmitted();

        // 重提后的新金额按两级额度重新校验：团队总预算 2400.00 不足 2500.00。
        setLimits("2400.00", "5000.00");
        HttpResponse<String> shortfall = approve(applicationId);
        assertError(shortfall, 409, "INSUFFICIENT_BUDGET");
        assertThat(messageOf(shortfall)).contains("团队");

        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(approvedAmountOf(applicationId)).isNull();
        assertThat(countOf("approval_record")).isEqualTo(1);
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");

        // 额度恢复到 2600.00 后，同一申请凭新快照（新报价 2374.00 ≤ 2500.00）按新金额批准。
        setLimits("2600.00", "5000.00");
        HttpResponse<String> approved = approve(applicationId);
        assertThat(approved.statusCode()).as("额度足够且报价有效时应批准").isEqualTo(200);
        assertThat(dataOf(approved).path("approvedAmount").decimalValue()).isEqualByComparingTo("2500.00");
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(approvedAmountOf(applicationId)).isEqualByComparingTo("2500.00");
        assertThat(countOf("approval_record")).isEqualTo(2);
        assertThat(countOf("budget_transaction")).isEqualTo(2);
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("2500.00");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("2500.00");
    }

    @Test
    void applicationWithoutSnapshotCannotBeApproved() throws Exception {
        // 没有方案和报价快照的申请没有可核对的有效报价（规格复核清单「审批采用可核验的有效报价」）。
        long applicationId = insertApplicationWithoutSnapshot();

        HttpResponse<String> response = approve(applicationId);

        assertError(response, 409, "QUOTE_UPDATE_REQUIRED");
        assertThat(messageOf(response)).contains("快照");
        assertNoWrite(applicationId);
    }

    @Test
    void incompleteLatestQuoteLeavesApprovalOnRequestedAmount() throws Exception {
        long applicationId = submitPendingApplication(REQUESTED_AMOUNT);

        // 最新报价缺必收项：无法得出完整预计总费用，审批以申请金额和两项额度为准（规格 2.1）。
        insertQuote(offerId, new BigDecimal("9.50"), new BigDecimal("50.00"), null,
                LocalDateTime.now().minusMinutes(10), LocalDateTime.now().plusDays(7));

        HttpResponse<String> response = approve(applicationId);

        assertThat(response.statusCode()).as("费用数据不全不阻止批准").isEqualTo(200);
        assertThat(dataOf(response).path("approvedAmount").decimalValue()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(statusOf(applicationId)).isEqualTo("APPROVED");
        assertThat(teamOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
        assertThat(projectOccupiedBudget()).isEqualByComparingTo(REQUESTED_AMOUNT);
    }

    // ---- 夹具 ----

    /** 用 02 票的真实提交入口准备一笔待审批申请，返回申请编号。 */
    private long submitPendingApplication(String requestedAmount) throws Exception {
        HttpResponse<String> response = post(submissionPath(),
                submissionBody(projectId, offerId, requestedAmount, RENTAL_DURATION_HOURS),
                login(MEMBER_USERNAME));
        assertThat(response.statusCode()).as("提交夹具应成功返回 201").isEqualTo(201);
        return dataOf(response).path("applicationId").asLong();
    }

    /** 报价到期、退回、登记涨价报价并重提，返回仍待审批的原申请编号。 */
    private long expiredApplicationReturnedAndResubmitted() throws Exception {
        long applicationId = submitPendingApplication(REQUESTED_AMOUNT);
        expireStoredQuote(offerId);
        assertError(approve(applicationId), 409, "QUOTE_UPDATE_REQUIRED");

        HttpResponse<String> returned = post(decisionPath(applicationId),
                decisionBody("RETURN", "报价已到期，请更新后重提"), login(OWNER_USERNAME));
        assertThat(returned.statusCode()).as("退回应成功返回 200").isEqualTo(200);

        resubmitWithRaisedQuote(applicationId);
        return applicationId;
    }

    /** 申请人按新有效报价（预计总费用 2374.00）与 2500.00 申请金额重提原编号。 */
    private HttpResponse<String> resubmitWithRaisedQuote(long applicationId) throws Exception {
        insertQuote(offerId, new BigDecimal("12.00"), new BigDecimal("50.00"), new BigDecimal("20.00"),
                LocalDateTime.now().minusHours(1), LocalDateTime.now().plusDays(7));
        HttpResponse<String> response = put(resubmissionPath(applicationId),
                resubmissionBody(offerId, "2500.00", RENTAL_DURATION_HOURS), login(MEMBER_USERNAME));
        assertThat(response.statusCode()).as("重提应成功返回 200").isEqualTo(200);
        return response;
    }

    /** 直接写入一条待审批申请，不建快照，用于核对「没有可核对报价」的拒绝口径。 */
    private long insertApplicationWithoutSnapshot() {
        long memberId = accountId(MEMBER_USERNAME);
        jdbcTemplate.update("""
                INSERT INTO compute_application
                    (team_id, project_id, applicant_account_id, handler_account_id, offer_id,
                     requested_amount, approved_amount, currency, rental_duration_hours, status, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, NULL, 'CNY', 24, 'PENDING_APPROVAL', ?)
                """, teamId, projectId, memberId, memberId, offerId, new BigDecimal(REQUESTED_AMOUNT),
                Timestamp.valueOf(LocalDateTime.now()));
        return jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM compute_application", Long.class);
    }

    /** 拒绝后确认申请仍待审批，且审批记录、两级占用与流水都为零。 */
    private void assertNoWrite(long applicationId) {
        assertThat(statusOf(applicationId)).isEqualTo("PENDING_APPROVAL");
        assertThat(approvedAmountOf(applicationId)).isNull();
        assertThat(countOf("approval_record")).isZero();
        assertThat(countOf("budget_transaction")).isZero();
        assertThat(teamOccupiedBudget()).isEqualByComparingTo("0");
        assertThat(projectOccupiedBudget()).isEqualByComparingTo("0");
    }

    /** 把该方案已保存报价的到期时间改到过去，模拟申请存放期间报价到期。 */
    private void expireStoredQuote(long offer) {
        jdbcTemplate.update("UPDATE reference_quote SET expires_at = ? WHERE offer_id = ?",
                Timestamp.valueOf(LocalDateTime.now().minusHours(1)), offer);
    }

    /** 改写两级额度上限，用于制造额度不足；占用仍从零开始。 */
    private void setLimits(String teamTotalBudget, String projectLimit) {
        jdbcTemplate.update("UPDATE team_budget SET total_budget = ? WHERE team_id = ?",
                new BigDecimal(teamTotalBudget), teamId);
        jdbcTemplate.update("UPDATE project_budget SET project_limit = ? WHERE team_id = ? AND project_id = ?",
                new BigDecimal(projectLimit), teamId, projectId);
    }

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

    private long newProject(String name, long team) {
        jdbcTemplate.update("INSERT INTO project (name, team_id) VALUES (?, ?)", name, team);
        return jdbcTemplate.queryForObject("SELECT id FROM project WHERE name = ?", Long.class, name);
    }

    private void insertMembership(long team, long account) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, 'ACTIVE')",
                team, account);
    }

    /** 建立一个平台、GPU 型号与方案，并按卡计费写入一条完整报价，返回方案编号。 */
    private long newOfferWithQuote(BigDecimal unitPrice, BigDecimal fixedFee, BigDecimal mandatoryFee,
                                   LocalDateTime verifiedAt, LocalDateTime expiresAt) {
        String platformSource = "https://recheck-platform.example/platform";
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('核对平台', ?, 24, TRUE)
                """, platformSource);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = ?", Long.class, platformSource);
        String gpuSource = "https://vendor.example/recheck-a100";
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', ?)
                """, gpuSource);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = ?", Long.class, gpuSource);
        String offerSource = "https://recheck-platform.example/a100-8";
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', ?, 'https://recheck-platform.example/a100-8/order',
                        'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId, offerSource);
        long offer = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class, offerSource);
        insertQuote(offer, unitPrice, fixedFee, mandatoryFee, verifiedAt, expiresAt);
        return offer;
    }

    /** 给同一方案追加一条按卡计费的报价；必收项为空时表示费用数据不全。 */
    private void insertQuote(long offer, BigDecimal unitPrice, BigDecimal fixedFee, BigDecimal mandatoryFee,
                             LocalDateTime verifiedAt, LocalDateTime expiresAt) {
        insertQuote(offer, "CNY", unitPrice, fixedFee, mandatoryFee, verifiedAt, expiresAt);
    }

    /** 按指定币种追加一条按卡计费的报价。 */
    private void insertQuote(long offer, String currency, BigDecimal unitPrice, BigDecimal fixedFee,
                             BigDecimal mandatoryFee, LocalDateTime verifiedAt, LocalDateTime expiresAt) {
        jdbcTemplate.update("""
                INSERT INTO reference_quote
                    (offer_id, source_url, currency, billing_mode, unit_price, fixed_fee,
                     billing_quantity, mandatory_fee, verified_at, expires_at)
                VALUES (?, ?, ?, 'PER_GPU_HOUR', ?, ?, 8.0000, ?, ?, ?)
                """, offer, "https://recheck-platform.example/a100-8/quote/" + verifiedAt, currency,
                unitPrice, fixedFee, mandatoryFee, Timestamp.valueOf(verifiedAt),
                Timestamp.valueOf(expiresAt));
    }

    private long platformIdOf(long offer) {
        return jdbcTemplate.queryForObject("SELECT platform_id FROM offer WHERE id = ?", Long.class, offer);
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    private BigDecimal teamOccupiedBudget() {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM team_budget WHERE team_id = ?", BigDecimal.class, teamId);
    }

    private BigDecimal projectOccupiedBudget() {
        return jdbcTemplate.queryForObject(
                "SELECT occupied_budget FROM project_budget WHERE team_id = ? AND project_id = ?",
                BigDecimal.class, teamId, projectId);
    }

    private String statusOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM compute_application WHERE id = ?", String.class, applicationId);
    }

    private BigDecimal approvedAmountOf(long applicationId) {
        return jdbcTemplate.queryForObject(
                "SELECT approved_amount FROM compute_application WHERE id = ?", BigDecimal.class, applicationId);
    }

    private long countOf(String table) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return count == null ? 0L : count;
    }

    // ---- HTTP ----

    private String submissionPath() {
        return "/api/v1/teams/" + teamId + "/applications";
    }

    private String decisionPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/decisions";
    }

    private String resubmissionPath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/resubmission";
    }

    private HttpResponse<String> approve(long applicationId) throws Exception {
        return post(decisionPath(applicationId), decisionBody("APPROVE", null), login(OWNER_USERNAME));
    }

    private String submissionBody(long project, long offer, String requestedAmount, String durationHours)
            throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("projectId", String.valueOf(project));
        body.put("offerId", String.valueOf(offer));
        body.put("requestedAmount", requestedAmount);
        body.put("rentalDurationHours", durationHours);
        return objectMapper.writeValueAsString(body);
    }

    private String resubmissionBody(long offer, String requestedAmount, String durationHours) throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("offerId", String.valueOf(offer));
        body.put("requestedAmount", requestedAmount);
        body.put("rentalDurationHours", durationHours);
        return objectMapper.writeValueAsString(body);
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

    private HttpResponse<String> put(String path, String jsonBody, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(jsonBody));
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
