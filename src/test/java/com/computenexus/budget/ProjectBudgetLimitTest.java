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
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 03 票验收：配置和查询项目上限。
 *
 * <p>使用真实内嵌容器、真实 H2 + Flyway 迁移、真实登录会话与真实团队成员关系，
 * 全部经正式入口 {@code GET/PUT /api/v1/teams/{teamId}/projects/{projectId}/budget} 验证。
 *
 * <p>本票只覆盖项目上限配置与查询：项目上限合计可以超过团队总预算，配置项目上限
 * 不改变团队可用预算；上限下限为该项目已确认支出与已占用预算之和。
 * 审批占用、并发审批、流水与结算属 04–06 票。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProjectBudgetLimitTest {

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
     * 共享 H2 内存库在测试类之间保留数据：按外键方向先清项目预算与团队预算，
     * 再清项目、成员关系、团队与账号。
     */
    @BeforeEach
    @AfterEach
    void cleanBudgetTables() {
        jdbcTemplate.update("DELETE FROM project_budget");
        jdbcTemplate.update("DELETE FROM team_budget");
        jdbcTemplate.update("DELETE FROM project");
        jdbcTemplate.update("DELETE FROM team_membership");
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
    }

    @Test
    void projectLimitsMaySumAboveTeamBudgetAndLeaveAvailableBudgetUntouched() throws Exception {
        Long ownerId = register("project-owner-a");
        Team team = newTeam("项目预算团队A", ownerId);
        insertTeamBudget(team.getId(), "CNY", "1000.00", "0.00", "0.00");
        Long firstProject = insertProject("项目A-一", team.getId());
        Long secondProject = insertProject("项目A-二", team.getId());

        String ownerSession = login("project-owner-a");

        // 两次配置分别成功：700.00 + 800.00 已高于团队总预算 1000.00。
        HttpResponse<String> first = putLimit(team.getId(), firstProject, ownerSession, "700.00");
        assertThat(first.statusCode()).isEqualTo(200);
        JsonNode firstData = successData(first);
        assertThat(firstData.path("projectLimit").decimalValue()).isEqualByComparingTo("700.00");
        assertThat(firstData.path("confirmedExpense").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(firstData.path("occupiedBudget").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(firstData.path("remainingLimit").decimalValue()).isEqualByComparingTo("700.00");

        HttpResponse<String> second = putLimit(team.getId(), secondProject, ownerSession, "800.00");
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(successData(second).path("projectLimit").decimalValue()).isEqualByComparingTo("800.00");

        // 团队总预算与可用预算保持原值：项目上限合计不占用团队额度。
        JsonNode teamBudget = successData(get("/api/v1/teams/" + team.getId() + "/budget", ownerSession));
        assertThat(teamBudget.path("totalBudget").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(teamBudget.path("occupiedBudget").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(teamBudget.path("confirmedExpense").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("1000.00");

        // 两次配置均可回查。
        assertProjectBudget(team.getId(), firstProject, ownerSession, "700.00", "0.00", "0.00", "700.00");
        assertProjectBudget(team.getId(), secondProject, ownerSession, "800.00", "0.00", "0.00", "800.00");
        assertStoredLimit(firstProject, "700.00");
        assertStoredLimit(secondProject, "800.00");
    }

    @Test
    void loweringBelowConfirmedExpenseAndOccupiedBudgetKeepsOriginalLimit() throws Exception {
        Long ownerId = register("project-owner-b");
        Team team = newTeam("项目预算团队B", ownerId);
        insertTeamBudget(team.getId(), "CNY", "5000.00", "0.00", "0.00");
        Long projectId = insertProject("项目B-一", team.getId());
        insertProjectBudget(team.getId(), projectId, "1000.00", "200.00", "300.00");
        String ownerSession = login("project-owner-b");

        // 下限为该项目已确认支出与已占用预算之和 500.00；再低一分即拒绝并保留原上限。
        assertError(putLimit(team.getId(), projectId, ownerSession, "499.99"),
                409, "BUDGET_LIMIT_TOO_LOW");
        assertStoredLimit(projectId, "1000.00");

        // 拒绝后团队预算同样不受影响。
        JsonNode teamBudget = successData(get("/api/v1/teams/" + team.getId() + "/budget", ownerSession));
        assertThat(teamBudget.path("availableBudget").decimalValue()).isEqualByComparingTo("5000.00");

        // 恰等于下限允许，项目剩余额度归零。
        assertProjectBudget(team.getId(), projectId, ownerSession, "1000.00", "200.00", "300.00", "500.00");
        HttpResponse<String> atFloor = putLimit(team.getId(), projectId, ownerSession, "500.00");
        assertThat(atFloor.statusCode()).isEqualTo(200);
        assertThat(successData(atFloor).path("remainingLimit").decimalValue()).isEqualByComparingTo("0.00");
        assertStoredLimit(projectId, "500.00");
    }

    @Test
    void projectMustBelongToTeamInPathAndOnlyTeamOwnerMayReadOrConfigure() throws Exception {
        Long ownerA = register("project-owner-c");
        Long memberA = register("project-member-c");
        Long ownerB = register("project-owner-d");
        Team teamA = newTeam("项目预算团队C", ownerA);
        Team teamB = newTeam("项目预算团队D", ownerB);
        insertTeamBudget(teamA.getId(), "CNY", "1000.00", "0.00", "0.00");
        Long projectA = insertProject("项目C-一", teamA.getId());
        Long projectB = insertProject("项目D-一", teamB.getId());
        Long legacyProject = insertProjectWithoutTeam("项目C-遗留");
        insertProjectBudget(teamA.getId(), projectA, "600.00", "0.00", "0.00");
        insertProjectBudget(teamB.getId(), projectB, "700.00", "0.00", "0.00");
        insertMembership(teamA.getId(), memberA, TeamMembershipStatus.ACTIVE);

        String memberSession = login("project-member-c");
        String ownerBSession = login("project-owner-d");

        // 普通成员在所属团队内可见团队预算，但项目预算的读取与配置都只限负责人。
        assertError(get(projectPath(teamA.getId(), projectA), memberSession), 403, "FORBIDDEN");
        assertError(putLimit(teamA.getId(), projectA, memberSession, "900.00"), 403, "FORBIDDEN");
        assertStoredLimit(projectA, "600.00");

        // 其他团队负责人：团队范围即不可见，读取与配置都按团队拒绝。
        assertError(get(projectPath(teamA.getId(), projectA), ownerBSession), 404, "TEAM_NOT_FOUND");
        assertError(putLimit(teamA.getId(), projectA, ownerBSession, "900.00"), 404, "TEAM_NOT_FOUND");
        assertStoredLimit(projectA, "600.00");

        String ownerASession = login("project-owner-c");

        // 所属团队负责人但项目不属于该团队：按项目不存在拒绝，且不能改写他人项目上限。
        assertError(get(projectPath(teamA.getId(), projectB), ownerASession), 404, "PROJECT_NOT_FOUND");
        assertError(putLimit(teamA.getId(), projectB, ownerASession, "900.00"), 404, "PROJECT_NOT_FOUND");
        assertStoredLimit(projectB, "700.00");

        // 项目归属先于金额校验：他人项目即使带非法金额也按项目不存在返回，不暴露校验细节。
        assertError(putLimit(teamA.getId(), projectB, ownerASession, "-1.00"), 404, "PROJECT_NOT_FOUND");

        // 未带团队归属的历史项目同样不在本团队范围内。
        assertError(putLimit(teamA.getId(), legacyProject, ownerASession, "100.00"), 404, "PROJECT_NOT_FOUND");

        // 不存在的项目编号按项目不存在拒绝。
        assertError(get(projectPath(teamA.getId(), 999_999L), ownerASession), 404, "PROJECT_NOT_FOUND");

        // 未登录读取与配置都被拒绝。
        assertError(get(projectPath(teamA.getId(), projectA), null), 401, "AUTH_REQUIRED");
        assertError(putLimit(teamA.getId(), projectA, null, "900.00"), 401, "AUTH_REQUIRED");

        // 所属团队负责人仍可读取与配置本项目。
        assertThat(get(projectPath(teamA.getId(), projectA), ownerASession).statusCode()).isEqualTo(200);
        assertThat(putLimit(teamA.getId(), projectA, ownerASession, "650.00").statusCode()).isEqualTo(200);
    }

    @Test
    void unconfiguredProjectBudgetReturnsBudgetNotFound() throws Exception {
        Long ownerId = register("project-owner-e");
        Team team = newTeam("项目预算团队E", ownerId);
        insertTeamBudget(team.getId(), "CNY", "1000.00", "0.00", "0.00");
        Long projectId = insertProject("项目E-一", team.getId());
        String ownerSession = login("project-owner-e");

        // 项目存在但尚无项目预算。
        assertError(get(projectPath(team.getId(), projectId), ownerSession), 404, "BUDGET_NOT_FOUND");
        assertThat(projectBudgetCount(projectId)).isZero();

        // 首次配置后即可回查同一上限。
        assertThat(putLimit(team.getId(), projectId, ownerSession, "300.00").statusCode()).isEqualTo(200);
        assertProjectBudget(team.getId(), projectId, ownerSession, "300.00", "0.00", "0.00", "300.00");
    }

    @Test
    void amountOutsideConfiguredPrecisionIsRejected() throws Exception {
        Long ownerId = register("project-owner-f");
        Team team = newTeam("项目预算团队F", ownerId);
        insertTeamBudget(team.getId(), "CNY", "1000.00", "0.00", "0.00");
        Long configuredProject = insertProject("项目F-一", team.getId());
        Long freshProject = insertProject("项目F-二", team.getId());
        insertProjectBudget(team.getId(), configuredProject, "400.00", "0.00", "0.00");
        String ownerSession = login("project-owner-f");

        // 负数、缺失与超过两位小数都不是可用金额，统一 422 且不改动原有数据。
        assertError(putLimit(team.getId(), configuredProject, ownerSession, "-1.00"),
                422, "INVALID_AMOUNT");
        assertError(putLimit(team.getId(), configuredProject, ownerSession, null),
                422, "INVALID_AMOUNT");
        assertError(putLimit(team.getId(), configuredProject, ownerSession, "400.001"),
                422, "INVALID_AMOUNT");
        assertStoredLimit(configuredProject, "400.00");

        // 尚未配置的项目也不会因为非法金额留下半条记录。
        assertError(putLimit(team.getId(), freshProject, ownerSession, "10.005"),
                422, "INVALID_AMOUNT");
        assertThat(projectBudgetCount(freshProject)).isZero();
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

    private Long insertProject(String name, Long teamId) {
        jdbcTemplate.update("INSERT INTO project (name, team_id) VALUES (?, ?)", name, teamId);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM project WHERE name = ? AND team_id = ? ORDER BY id DESC LIMIT 1",
                Long.class, name, teamId);
    }

    private Long insertProjectWithoutTeam(String name) {
        jdbcTemplate.update("INSERT INTO project (name, team_id) VALUES (?, NULL)", name);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM project WHERE name = ? AND team_id IS NULL ORDER BY id DESC LIMIT 1",
                Long.class, name);
    }

    private void insertMembership(Long teamId, Long accountId, TeamMembershipStatus status) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, ?)",
                teamId, accountId, status.name());
    }

    private void insertTeamBudget(Long teamId, String currency, String total, String confirmed, String occupied) {
        jdbcTemplate.update("INSERT INTO team_budget "
                        + "(team_id, currency, total_budget, confirmed_expense, occupied_budget) "
                        + "VALUES (?, ?, ?, ?, ?)",
                teamId, currency, new BigDecimal(total), new BigDecimal(confirmed), new BigDecimal(occupied));
    }

    private void insertProjectBudget(Long teamId, Long projectId, String limit, String confirmed, String occupied) {
        jdbcTemplate.update("INSERT INTO project_budget "
                        + "(team_id, project_id, project_limit, confirmed_expense, occupied_budget) "
                        + "VALUES (?, ?, ?, ?, ?)",
                teamId, projectId, new BigDecimal(limit), new BigDecimal(confirmed), new BigDecimal(occupied));
    }

    private void assertStoredLimit(Long projectId, String expected) {
        assertThat((BigDecimal) projectBudgetRow(projectId).get("project_limit")).isEqualByComparingTo(expected);
    }

    private Map<String, Object> projectBudgetRow(Long projectId) {
        return jdbcTemplate.queryForMap("SELECT project_limit, confirmed_expense, occupied_budget "
                + "FROM project_budget WHERE project_id = ?", projectId);
    }

    private Integer projectBudgetCount(Long projectId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM project_budget WHERE project_id = ?", Integer.class, projectId);
    }

    private void assertProjectBudget(Long teamId, Long projectId, String sessionId, String limit,
                                     String confirmed, String occupied, String remaining) throws Exception {
        JsonNode data = successData(get(projectPath(teamId, projectId), sessionId));
        assertThat(data.path("projectLimit").decimalValue()).isEqualByComparingTo(limit);
        assertThat(data.path("confirmedExpense").decimalValue()).isEqualByComparingTo(confirmed);
        assertThat(data.path("occupiedBudget").decimalValue()).isEqualByComparingTo(occupied);
        assertThat(data.path("remainingLimit").decimalValue()).isEqualByComparingTo(remaining);
        assertThat(data.size()).isEqualTo(5);
        assertThat(data.path("currency").asText()).isEqualTo("CNY");
    }

    private JsonNode successData(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        return body.path("data");
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).as("HTTP 状态").isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).as("错误码").isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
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

    private HttpResponse<String> putLimit(Long teamId, Long projectId, String sessionId, String limit)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        if (limit != null) {
            body.put("projectLimit", new BigDecimal(limit));
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(url(projectPath(teamId, projectId))))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return send(builder);
    }

    private String projectPath(Long teamId, Long projectId) {
        return "/api/v1/teams/" + teamId + "/projects/" + projectId + "/budget";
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
