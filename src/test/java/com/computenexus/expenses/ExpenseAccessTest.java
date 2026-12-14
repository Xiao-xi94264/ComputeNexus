package com.computenexus.expenses;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Expense;
import com.computenexus.domain.ExpenseStatus;
import com.computenexus.domain.Project;
import com.computenexus.domain.Team;
import com.computenexus.domain.TeamMembershipStatus;
import com.computenexus.mapper.ProjectRepository;
import com.computenexus.service.ExpenseAccessGuard;
import com.computenexus.service.TeamService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 01 票验收：费用登记的读取范围与负责人校验。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移。身份一律来自真实登录：
 * 账号通过注册接口建立，团队、成员关系与算力申请按票面允许的数据库准备方式写入测试库，
 * 费用登记与费用凭证同样直接写入迁移后的表，再通过 HTTP 读取，验证范围判定作用于持久化记录。
 *
 * <p>申请人、同队另一名普通成员、所属团队负责人、另一团队负责人与无团队身份账号各自独立登录，
 * 接口会话语义与生产一致。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExpenseAccessTest {

    private static final String PASSWORD = "ExpenseAccess!2026";

    private static final String OWNER_A_USERNAME = "exp-owner-a";

    private static final String MEMBER_A1_USERNAME = "exp-member-a1";

    private static final String MEMBER_A2_USERNAME = "exp-member-a2";

    private static final String OWNER_B_USERNAME = "exp-owner-b";

    private static final String UNJOINED_USERNAME = "exp-unjoined";

    private static final String ADMIN_USERNAME = "exp-admin";

    private static final String TEAM_A_NAME = "费用团队A";

    private static final String TEAM_B_NAME = "费用团队B";

    private static final String EVIDENCE_LINK_ONE = "https://billing.example/expense-a1-1.png";

    private static final String EVIDENCE_LINK_TWO = "https://billing.example/expense-a1-2.pdf";

    private static final LocalDateTime EXPENSE_RECORDED_AT = LocalDateTime.of(2026, 12, 11, 11, 0);

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TeamService teamService;

    @Autowired
    private ProjectRepository projectRepository;

    @Autowired
    private ExpenseAccessGuard expenseAccessGuard;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private Long ownerAId;

    private Long memberA1Id;

    private Long memberA2Id;

    private Long ownerBId;

    private Long adminId;

    private Long teamAId;

    private Long teamBId;

    private Long projectA1Id;

    private Long projectB1Id;

    private Long offerId;

    @BeforeEach
    void prepareAccountsTeamsAndApplications() throws Exception {
        cleanTables();

        ownerAId = register(OWNER_A_USERNAME);
        memberA1Id = register(MEMBER_A1_USERNAME);
        memberA2Id = register(MEMBER_A2_USERNAME);
        ownerBId = register(OWNER_B_USERNAME);
        register(UNJOINED_USERNAME);
        adminId = register(ADMIN_USERNAME);
        markAdmin(adminId);

        teamAId = newTeam(TEAM_A_NAME, ownerAId);
        teamBId = newTeam(TEAM_B_NAME, ownerBId);
        projectA1Id = newProject("费用项目A1", teamAId);
        projectB1Id = newProject("费用项目B1", teamBId);

        // 演示团队标记用于验证读取结果带回模拟业务数据标记；团队 B 保持非演示。
        jdbcTemplate.update("UPDATE team SET simulated_business_data = TRUE WHERE id = ?", teamAId);

        insertMembership(teamAId, memberA1Id, TeamMembershipStatus.ACTIVE);
        insertMembership(teamAId, memberA2Id, TeamMembershipStatus.ACTIVE);
        // 管理员在本团队只是普通成员：管理员标记不参与费用读取范围。
        insertMembership(teamAId, adminId, TeamMembershipStatus.ACTIVE);

        offerId = insertOffer();
    }

    @AfterEach
    void cleanTables() {
        // 预算流水引用费用登记（结算流水带费用登记关联），先删流水再删费用登记。
        jdbcTemplate.update("DELETE FROM budget_transaction");
        jdbcTemplate.update("DELETE FROM expense_evidence");
        jdbcTemplate.update("DELETE FROM expense");
        jdbcTemplate.update("DELETE FROM compute_application");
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
    void applicantAndTeamOwnerReadOwnTeamExpenseWithEvidence() throws Exception {
        long applicationOfMemberA1 = insertApplication(teamAId, projectA1Id, memberA1Id, "APPROVED",
                new BigDecimal("100.00"), new BigDecimal("100.00"));
        long expenseId = insertExpense(applicationOfMemberA1, memberA1Id, new BigDecimal("75.00"),
                "PENDING_EXPENSE_CONFIRMATION");
        long firstEvidenceId = insertEvidence(expenseId, EVIDENCE_LINK_ONE);
        long secondEvidenceId = insertEvidence(expenseId, EVIDENCE_LINK_TWO);

        // 申请人本人：200，字段全部来自持久化记录。
        JsonNode own = expenseData(applicationOfMemberA1, login(MEMBER_A1_USERNAME));
        assertThat(own.path("expenseId").asLong()).isEqualTo(expenseId);
        assertThat(own.path("applicationId").asLong()).isEqualTo(applicationOfMemberA1);
        assertThat(own.path("registrarAccountId").asLong()).isEqualTo(memberA1Id);
        assertThat(own.path("registrarUsername").asText()).isEqualTo(MEMBER_A1_USERNAME);
        assertThat(own.path("currency").asText()).isEqualTo("CNY");
        assertThat(own.path("actualAmount").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(own.path("status").asText()).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(Instant.parse(own.path("recordedAt").asText())).isEqualTo(savedRecordedAt(expenseId));
        assertThat(own.path("simulatedBusinessData").asBoolean()).isTrue();

        // 费用凭证按记录顺序随费用登记一并返回。
        JsonNode evidence = own.path("evidences");
        assertThat(evidence).hasSize(2);
        assertThat(evidence.get(0).path("evidenceId").asLong()).isEqualTo(firstEvidenceId);
        assertThat(evidence.get(0).path("evidenceUrl").asText()).isEqualTo(EVIDENCE_LINK_ONE);
        assertThat(evidence.get(1).path("evidenceId").asLong()).isEqualTo(secondEvidenceId);
        assertThat(evidence.get(1).path("evidenceUrl").asText()).isEqualTo(EVIDENCE_LINK_TWO);

        // 所属团队负责人：可读取本团队其他成员登记的费用与凭证。
        JsonNode ownerView = expenseData(applicationOfMemberA1, login(OWNER_A_USERNAME));
        assertThat(ownerView.path("expenseId").asLong()).isEqualTo(expenseId);
        assertThat(ownerView.path("registrarUsername").asText()).isEqualTo(MEMBER_A1_USERNAME);

        // 非演示团队的费用登记带回 false，标记来自所属团队而不是常量。
        long applicationOfTeamB = insertApplication(teamBId, projectB1Id, ownerBId, "APPROVED",
                new BigDecimal("60.00"), new BigDecimal("60.00"));
        long expenseOfTeamB = insertExpense(applicationOfTeamB, ownerBId, new BigDecimal("50.00"),
                "PENDING_EXPENSE_CONFIRMATION");
        JsonNode otherTeam = expenseData(applicationOfTeamB, login(OWNER_B_USERNAME));
        assertThat(otherTeam.path("expenseId").asLong()).isEqualTo(expenseOfTeamB);
        assertThat(otherTeam.path("evidences")).isEmpty();
        assertThat(otherTeam.path("simulatedBusinessData").asBoolean()).isFalse();

        // 读取不改变记录。
        assertThat(savedStatus(expenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(savedActualAmount(expenseId)).isEqualByComparingTo("75.00");
        assertThat(evidenceCount(expenseId)).isEqualTo(2);
    }

    @Test
    void otherMemberAndCrossTeamIdentityCannotReadExpenseOrEvidence() throws Exception {
        long applicationOfMemberA1 = insertApplication(teamAId, projectA1Id, memberA1Id, "APPROVED",
                new BigDecimal("100.00"), new BigDecimal("100.00"));
        long expenseId = insertExpense(applicationOfMemberA1, memberA1Id, new BigDecimal("75.00"),
                "PENDING_EXPENSE_CONFIRMATION");
        insertEvidence(expenseId, EVIDENCE_LINK_ONE);

        // 同队另一名普通成员：看不到他人费用登记，也就拿不到凭证。
        HttpResponse<String> otherMember = get(expensePath(applicationOfMemberA1), login(MEMBER_A2_USERNAME));
        assertError(otherMember, 404, "EXPENSE_NOT_FOUND");

        // 其他团队负责人与无团队身份账号同样按不可见处理。
        assertError(get(expensePath(applicationOfMemberA1), login(OWNER_B_USERNAME)), 404, "EXPENSE_NOT_FOUND");
        assertError(get(expensePath(applicationOfMemberA1), login(UNJOINED_USERNAME)), 404, "EXPENSE_NOT_FOUND");
        // 管理员在本团队只是普通成员：管理员标记不扩大读取范围。
        assertError(get(expensePath(applicationOfMemberA1), login(ADMIN_USERNAME)), 404, "EXPENSE_NOT_FOUND");

        // 未知申请编号与超出查看范围的响应完全一致，不泄露申请编号是否存在。
        HttpResponse<String> unknownApplication = get(expensePath(9_999_999L), login(OWNER_A_USERNAME));
        assertError(unknownApplication, 404, "EXPENSE_NOT_FOUND");
        assertThat(objectMapper.readTree(unknownApplication.body()))
                .isEqualTo(objectMapper.readTree(otherMember.body()));

        // 申请可见但尚无费用登记：同样返回费用登记不存在。
        long applicationWithoutExpense = insertApplication(teamAId, projectA1Id, memberA1Id, "APPROVED",
                new BigDecimal("120.00"), new BigDecimal("120.00"));
        assertError(get(expensePath(applicationWithoutExpense), login(MEMBER_A1_USERNAME)),
                404, "EXPENSE_NOT_FOUND");

        // 非法申请编号按不可见处理，与未知编号一致。
        assertError(get("/api/v1/applications/abc/expense", login(MEMBER_A1_USERNAME)),
                404, "EXPENSE_NOT_FOUND");

        // 失败请求不改变记录，也不删除凭证。
        assertThat(savedStatus(expenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(evidenceCount(expenseId)).isEqualTo(1);
    }

    @Test
    void unauthenticatedRequestIsRejectedBeforeReadingExpense() throws Exception {
        long applicationOfMemberA1 = insertApplication(teamAId, projectA1Id, memberA1Id, "APPROVED",
                new BigDecimal("100.00"), new BigDecimal("100.00"));
        insertExpense(applicationOfMemberA1, memberA1Id, new BigDecimal("75.00"), "PENDING_EXPENSE_CONFIRMATION");

        assertError(get(expensePath(applicationOfMemberA1), null), 401, "AUTH_REQUIRED");
    }

    @Test
    void confirmationOwnerGuardAllowsOnlyOwnTeamOwner() throws Exception {
        long applicationOfMemberA1 = insertApplication(teamAId, projectA1Id, memberA1Id, "APPROVED",
                new BigDecimal("100.00"), new BigDecimal("100.00"));
        long expenseId = insertExpense(applicationOfMemberA1, memberA1Id, new BigDecimal("75.00"),
                "PENDING_EXPENSE_CONFIRMATION");

        // 所属团队负责人通过负责人校验，并取回费用登记供确认入口继续使用；校验本身不改变记录。
        Expense confirmable = expenseAccessGuard.requireOwner(expenseId, ownerAId);
        assertThat(confirmable.getId()).isEqualTo(expenseId);
        assertThat(confirmable.getStatus()).isEqualTo(ExpenseStatus.PENDING_EXPENSE_CONFIRMATION);
        assertThat(savedStatus(expenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");

        // 普通成员（含申请人本人）可见但没有确认权：拒绝。
        assertOwnerForbidden(expenseId, memberA1Id);
        // 同队其他成员、管理员（本团队只是成员）、其他团队负责人与无团队身份账号看不到登记：按不可见处理。
        assertOwnerInvisible(expenseId, memberA2Id);
        assertOwnerInvisible(expenseId, adminId);
        assertOwnerInvisible(expenseId, ownerBId);
        assertOwnerInvisible(expenseId, accountId(UNJOINED_USERNAME));

        // 不存在的费用登记与不可见结果一致。
        assertOwnerInvisible(9_999_999L, ownerAId);

        // 被拒绝的确认尝试不改变状态与金额。
        assertThat(savedStatus(expenseId)).isEqualTo("PENDING_EXPENSE_CONFIRMATION");
        assertThat(savedActualAmount(expenseId)).isEqualByComparingTo("75.00");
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
        Team team = teamService.initializeTeam(name, ownerAccountId);
        return team.getId();
    }

    private long newProject(String name, Long teamId) {
        return projectRepository.save(new Project(name, teamId)).getId();
    }

    private void markAdmin(Long accountId) {
        jdbcTemplate.update("UPDATE account SET is_admin = TRUE WHERE id = ?", accountId);
    }

    private void insertMembership(Long teamId, Long accountId, TeamMembershipStatus status) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, ?)",
                teamId, accountId, status.name());
    }

    /**
     * 写入一条可展示的最低报价，供申请记录引用算力租赁方案。
     */
    private long insertOffer() {
        jdbcTemplate.update("""
                INSERT INTO platform (name, source_url, quote_validity_hours, mainland_china_verified)
                VALUES ('费用平台', 'https://expense-platform.example', 24, TRUE)
                """);
        Long platformId = jdbcTemplate.queryForObject(
                "SELECT id FROM platform WHERE source_url = 'https://expense-platform.example'", Long.class);
        jdbcTemplate.update("""
                INSERT INTO gpu_model (name, parameters, source_url)
                VALUES ('NVIDIA A100 80GB', '80GB HBM2e', 'https://vendor.example/expense-a100')
                """);
        Long gpuModelId = jdbcTemplate.queryForObject(
                "SELECT id FROM gpu_model WHERE source_url = 'https://vendor.example/expense-a100'", Long.class);
        jdbcTemplate.update("""
                INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, source_url,
                                   rental_entry_url, entry_status)
                VALUES (?, ?, 8, '2 x 32 vCPU / 256GB', 'https://expense-platform.example/a100-8',
                        'https://expense-platform.example/a100-8/order', 'CONFIRMED_AVAILABLE')
                """, platformId, gpuModelId);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = 'https://expense-platform.example/a100-8'", Long.class);
    }

    private long insertApplication(Long teamId, Long projectId, Long applicantAccountId, String status,
                                   BigDecimal requestedAmount, BigDecimal approvedAmount) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO compute_application
                        (team_id, project_id, applicant_account_id, handler_account_id, offer_id,
                         requested_amount, approved_amount, currency, rental_duration_hours, status, recorded_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, teamId);
            statement.setLong(2, projectId);
            statement.setLong(3, applicantAccountId);
            statement.setLong(4, applicantAccountId);
            statement.setLong(5, offerId);
            statement.setBigDecimal(6, requestedAmount);
            statement.setBigDecimal(7, approvedAmount);
            statement.setString(8, "CNY");
            statement.setBigDecimal(9, new BigDecimal("24.00"));
            statement.setString(10, status);
            statement.setTimestamp(11, Timestamp.valueOf(EXPENSE_RECORDED_AT.minusHours(2)));
            return statement;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    private long insertExpense(long applicationId, long registrarAccountId, BigDecimal actualAmount, String status) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO expense (application_id, registrar_account_id, currency, actual_amount, status,
                                         recorded_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, applicationId);
            statement.setLong(2, registrarAccountId);
            statement.setString(3, "CNY");
            statement.setBigDecimal(4, actualAmount);
            statement.setString(5, status);
            statement.setTimestamp(6, Timestamp.valueOf(EXPENSE_RECORDED_AT));
            return statement;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    private long insertEvidence(long expenseId, String evidenceUrl) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO expense_evidence (expense_id, evidence_url, recorded_at) VALUES (?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, expenseId);
            statement.setString(2, evidenceUrl);
            statement.setTimestamp(3, Timestamp.valueOf(EXPENSE_RECORDED_AT));
            return statement;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    // ---- HTTP ----

    private JsonNode expenseData(long applicationId, String sessionId) throws Exception {
        HttpResponse<String> response = get(expensePath(applicationId), sessionId);
        assertThat(response.statusCode()).as("费用登记应成功返回").isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        return body.path("data");
    }

    private String expensePath(long applicationId) {
        return "/api/v1/applications/" + applicationId + "/expense";
    }

    private void assertError(HttpResponse<String> response, int expectedStatus, String expectedCode) throws Exception {
        assertThat(response.statusCode()).isEqualTo(expectedStatus);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(expectedCode);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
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
        String sessionId = extractSessionId(response);
        assertThat(sessionId).isNotBlank();
        return sessionId;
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

    private String savedStatus(long expenseId) {
        return jdbcTemplate.queryForObject("SELECT status FROM expense WHERE id = ?", String.class, expenseId);
    }

    private BigDecimal savedActualAmount(long expenseId) {
        return jdbcTemplate.queryForObject("SELECT actual_amount FROM expense WHERE id = ?", BigDecimal.class,
                expenseId);
    }

    private Instant savedRecordedAt(long expenseId) {
        Timestamp recordedAt = jdbcTemplate.queryForObject("SELECT recorded_at FROM expense WHERE id = ?",
                Timestamp.class, expenseId);
        return recordedAt.toInstant();
    }

    private long evidenceCount(long expenseId) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM expense_evidence WHERE expense_id = ?",
                Long.class, expenseId);
        return count == null ? 0L : count;
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    /**
     * 负责人校验是费用确认入口共用的门禁：可见但没有确认权的普通成员在此处就被拒绝。
     */
    private void assertOwnerForbidden(long expenseId, long accountId) {
        assertThatThrownBy(() -> expenseAccessGuard.requireOwner(expenseId, accountId))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.EXPENSE_FORBIDDEN));
    }

    /**
     * 超出查看范围的调用者连费用登记是否存在都不应得知。
     */
    private void assertOwnerInvisible(long expenseId, long accountId) {
        assertThatThrownBy(() -> expenseAccessGuard.requireOwner(expenseId, accountId))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.EXPENSE_NOT_FOUND));
    }
}
