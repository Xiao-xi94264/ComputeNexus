package com.computenexus.budget;

import com.computenexus.domain.Team;
import com.computenexus.domain.TeamMembershipStatus;
import com.computenexus.service.TeamService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 01 票验收：团队预算读取与维护门禁。
 *
 * <p>使用真实内嵌容器、真实 H2 + Flyway 迁移、真实登录会话与真实团队成员关系。
 * 读取入口是本票的正式 HTTP 入口；预算配置与完整流水尚无正式处理器，
 * 由测试源集内的 {@link BudgetGateTestController} 调用同一套门禁验证维护与流水范围。
 *
 * <p>验收数据直接按迁移后的最小表结构写入，不并入正式种子数据。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(BudgetGateTestController.class)
class TeamBudgetAccessTest {

    private static final String PASSWORD = "S3cret!Pass";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TeamService teamService;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    /**
     * 共享 H2 内存库在测试类之间保留数据：按外键方向先清预算，再清成员关系、团队与账号。
     */
    @BeforeEach
    @AfterEach
    void cleanBudgetTables() {
        jdbcTemplate.update("DELETE FROM team_budget");
        jdbcTemplate.update("DELETE FROM team_membership");
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
    }

    @Test
    void anonymousBudgetRequestsReturnUnauthorized() throws Exception {
        Long ownerId = register("budget-owner-a");
        Long teamId = newTeam("预算团队A", ownerId).getId();
        insertBudget(teamId, "CNY", "1000.00", "200.00", "300.00");

        // 未登录读团队预算：401，且不返回任何预算字段。
        assertError(get("/api/v1/teams/" + teamId + "/budget", null), 401, "AUTH_REQUIRED");

        // 未登录尝试修改额度：401。
        assertError(putTotalBudget(teamId, null, "1200.00"), 401, "AUTH_REQUIRED");

        // 未登录读取完整流水：401。
        assertError(get("/api/v1/teams/" + teamId + "/budget-transactions", null), 401, "AUTH_REQUIRED");

        // 全部拒绝后预算数据不变。
        assertBudget(teamId, "1000.00", "200.00", "300.00");
    }

    @Test
    void activeMemberSeesOnlyAvailableBudgetAndCurrencyAndCannotMaintainOrReadLedger() throws Exception {
        Long ownerId = register("budget-owner-b");
        Long memberId = register("budget-member-b");
        Team team = newTeam("预算团队B", ownerId);
        insertMembership(team.getId(), memberId, TeamMembershipStatus.ACTIVE);
        insertBudget(team.getId(), "CNY", "1000.00", "200.00", "300.00");

        String memberSession = login("budget-member-b");

        // 有效成员可读所属团队预算：只返回可用预算与币种。
        HttpResponse<String> read = get("/api/v1/teams/" + team.getId() + "/budget", memberSession);
        assertThat(read.statusCode()).isEqualTo(200);
        JsonNode readBody = objectMapper.readTree(read.body());
        assertThat(readBody.path("code").asText()).isEqualTo("0");
        JsonNode data = readBody.path("data");
        assertThat(data.size()).isEqualTo(2);
        assertThat(data.path("currency").asText()).isEqualTo("CNY");
        assertThat(data.path("availableBudget").decimalValue()).isEqualByComparingTo("500.00");
        assertThat(data.has("totalBudget")).isFalse();
        assertThat(data.has("occupiedBudget")).isFalse();
        assertThat(data.has("confirmedExpense")).isFalse();

        // 同一账号修改额度被拒绝：403，额度与余额不变。
        assertError(putTotalBudget(team.getId(), memberSession, "1200.00"), 403, "FORBIDDEN");
        assertBudget(team.getId(), "1000.00", "200.00", "300.00");

        // 同一账号读取完整流水被拒绝：403。
        assertError(get("/api/v1/teams/" + team.getId() + "/budget-transactions", memberSession), 403, "FORBIDDEN");
    }

    @Test
    void ownerReadsFullBudgetAndMaintainsOwnTeamOnly() throws Exception {
        Long ownerA = register("budget-owner-c");
        Long ownerB = register("budget-owner-d");
        Team teamA = newTeam("预算团队C", ownerA);
        Team teamB = newTeam("预算团队D", ownerB);
        insertBudget(teamA.getId(), "CNY", "1000.00", "200.00", "300.00");
        insertBudget(teamB.getId(), "USD", "2000.00", "0.00", "0.00");

        String ownerASession = login("budget-owner-c");
        String ownerBSession = login("budget-owner-d");

        // 所属团队负责人读取完整预算：额度、占用、支出与可用额度。
        HttpResponse<String> ownRead = get("/api/v1/teams/" + teamA.getId() + "/budget", ownerASession);
        assertThat(ownRead.statusCode()).isEqualTo(200);
        JsonNode own = objectMapper.readTree(ownRead.body());
        assertThat(own.path("code").asText()).isEqualTo("0");
        JsonNode ownData = own.path("data");
        assertThat(ownData.size()).isEqualTo(5);
        assertThat(ownData.path("currency").asText()).isEqualTo("CNY");
        assertThat(ownData.path("totalBudget").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(ownData.path("occupiedBudget").decimalValue()).isEqualByComparingTo("300.00");
        assertThat(ownData.path("confirmedExpense").decimalValue()).isEqualByComparingTo("200.00");
        assertThat(ownData.path("availableBudget").decimalValue()).isEqualByComparingTo("500.00");

        // 所属团队负责人通过维护门禁。
        HttpResponse<String> ownUpdate = putTotalBudget(teamA.getId(), ownerASession, "1200.00");
        assertThat(ownUpdate.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(ownUpdate.body()).path("code").asText()).isEqualTo("0");
        assertBudget(teamA.getId(), "1200.00", "200.00", "300.00");

        // 所属团队负责人通过完整流水门禁（本票不建流水表，空页只证明读取范围）。
        HttpResponse<String> ownLedger = get("/api/v1/teams/" + teamA.getId() + "/budget-transactions",
                ownerASession);
        assertThat(ownLedger.statusCode()).isEqualTo(200);
        JsonNode ledger = objectMapper.readTree(ownLedger.body());
        assertThat(ledger.path("code").asText()).isEqualTo("0");
        assertThat(ledger.path("data").path("totalItems").asLong()).isZero();

        // 其他团队负责人读取目标团队预算：404 TEAM_NOT_FOUND。
        assertError(get("/api/v1/teams/" + teamA.getId() + "/budget", ownerBSession), 404, "TEAM_NOT_FOUND");

        // 其他团队负责人修改目标团队额度：404 TEAM_NOT_FOUND，预算数据不变。
        assertError(putTotalBudget(teamA.getId(), ownerBSession, "9999.00"), 404, "TEAM_NOT_FOUND");
        assertBudget(teamA.getId(), "1200.00", "200.00", "300.00");

        // 其他团队负责人读取目标团队完整流水：404 TEAM_NOT_FOUND。
        assertError(get("/api/v1/teams/" + teamA.getId() + "/budget-transactions", ownerBSession),
                404, "TEAM_NOT_FOUND");

        // 同一负责人仍可读取自己团队的完整预算。
        HttpResponse<String> ownTeamB = get("/api/v1/teams/" + teamB.getId() + "/budget", ownerBSession);
        assertThat(ownTeamB.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(ownTeamB.body()).path("data").path("currency").asText())
                .isEqualTo("USD");
    }

    @Test
    void platformAdminIdentityDoesNotGrantTeamBudgetAccess() throws Exception {
        Long ownerId = register("budget-owner-e");
        Long adminId = register("budget-admin-e");
        markAdmin(adminId);
        Team team = newTeam("预算团队E", ownerId);
        insertBudget(team.getId(), "CNY", "1000.00", "200.00", "300.00");

        String adminSession = login("budget-admin-e");

        // 平台管理员不是该团队成员或负责人：读取、维护、流水全部不可见。
        assertError(get("/api/v1/teams/" + team.getId() + "/budget", adminSession), 404, "TEAM_NOT_FOUND");
        assertError(putTotalBudget(team.getId(), adminSession, "9999.00"), 404, "TEAM_NOT_FOUND");
        assertError(get("/api/v1/teams/" + team.getId() + "/budget-transactions", adminSession),
                404, "TEAM_NOT_FOUND");
        assertBudget(team.getId(), "1000.00", "200.00", "300.00");
    }

    @Test
    void inactiveMembershipLosesBudgetReadScope() throws Exception {
        Long ownerId = register("budget-owner-f");
        Long memberId = register("budget-member-f");
        Team team = newTeam("预算团队F", ownerId);
        insertMembership(team.getId(), memberId, TeamMembershipStatus.ACTIVE);
        insertBudget(team.getId(), "CNY", "1000.00", "200.00", "300.00");

        String memberSession = login("budget-member-f");
        for (TeamMembershipStatus inactive : List.of(TeamMembershipStatus.LEFT,
                TeamMembershipStatus.REMOVED, TeamMembershipStatus.ACCOUNT_DISABLED)) {
            jdbcTemplate.update("UPDATE team_membership SET status = ? WHERE team_id = ? AND account_id = ?",
                    inactive.name(), team.getId(), memberId);
            assertError(get("/api/v1/teams/" + team.getId() + "/budget", memberSession),
                    404, "TEAM_NOT_FOUND");
        }

        // 负责人身份独立于成员关系，仍可读取完整预算。
        HttpResponse<String> ownerRead = get("/api/v1/teams/" + team.getId() + "/budget",
                login("budget-owner-f"));
        assertThat(ownerRead.statusCode()).isEqualTo(200);
    }

    @Test
    void teamWithoutBudgetReturnsBudgetNotFound() throws Exception {
        Long ownerId = register("budget-owner-g");
        Long memberId = register("budget-member-g");
        Team team = newTeam("预算团队G", ownerId);
        insertMembership(team.getId(), memberId, TeamMembershipStatus.ACTIVE);

        assertError(get("/api/v1/teams/" + team.getId() + "/budget", login("budget-owner-g")),
                404, "BUDGET_NOT_FOUND");
        assertError(get("/api/v1/teams/" + team.getId() + "/budget", login("budget-member-g")),
                404, "BUDGET_NOT_FOUND");

        // 非成员不可见团队，按团队范围拒绝而不是暴露预算是否存在。
        register("budget-outsider-g");
        assertError(get("/api/v1/teams/" + team.getId() + "/budget", login("budget-outsider-g")),
                404, "TEAM_NOT_FOUND");
    }

    private Long register(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(url("/api/v1/auth/register")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
        assertThat(response.statusCode()).isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("id").asLong();
    }

    private Team newTeam(String name, Long ownerAccountId) {
        return teamService.initializeTeam(name, ownerAccountId);
    }

    private void insertMembership(Long teamId, Long accountId, TeamMembershipStatus status) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, ?)",
                teamId, accountId, status.name());
    }

    private void insertBudget(Long teamId, String currency, String total, String confirmed, String occupied) {
        jdbcTemplate.update("INSERT INTO team_budget "
                        + "(team_id, currency, total_budget, confirmed_expense, occupied_budget) "
                        + "VALUES (?, ?, ?, ?, ?)",
                teamId, currency, new BigDecimal(total), new BigDecimal(confirmed), new BigDecimal(occupied));
    }

    private void markAdmin(Long accountId) {
        jdbcTemplate.update("UPDATE account SET is_admin = TRUE WHERE id = ?", accountId);
    }

    private void assertBudget(Long teamId, String total, String confirmed, String occupied) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT total_budget, confirmed_expense, occupied_budget FROM team_budget WHERE team_id = ?",
                teamId);
        assertThat((BigDecimal) row.get("total_budget")).isEqualByComparingTo(total);
        assertThat((BigDecimal) row.get("confirmed_expense")).isEqualByComparingTo(confirmed);
        assertThat((BigDecimal) row.get("occupied_budget")).isEqualByComparingTo(occupied);
    }

    private JsonNode assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).as("HTTP 状态").isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).as("错误码").isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
        return body;
    }

    private String login(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(url("/api/v1/auth/login")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
        assertThat(response.statusCode()).isEqualTo(200);
        String sessionId = extractSessionId(response);
        assertThat(sessionId).isNotBlank();
        return sessionId;
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return send(builder);
    }

    private HttpResponse<String> putTotalBudget(Long teamId, String sessionId, String total) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(url("/api/v1/teams/" + teamId + "/budget")))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(Map.of("totalBudget", new BigDecimal(total)))));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return send(builder);
    }

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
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
