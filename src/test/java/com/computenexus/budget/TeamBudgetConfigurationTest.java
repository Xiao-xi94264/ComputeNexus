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
 * 02 票验收：负责人配置团队总预算与固定币种。
 *
 * <p>使用真实内嵌容器、真实 H2 + Flyway 迁移、真实登录会话与真实团队成员关系，
 * 全部经正式入口 {@code PUT /api/v1/teams/{teamId}/budget} 与 {@code GET .../budget} 验证。
 *
 * <p>本票不覆盖项目上限、审批占用、并发审批与结算，相关规则属 03–05 票。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TeamBudgetConfigurationTest {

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
    void ownerConfiguresBudgetForTheFirstTimeAndReadsItBack() throws Exception {
        Long ownerId = register("config-owner-a");
        Long teamId = newTeam("配置团队A", ownerId).getId();
        String ownerSession = login("config-owner-a");

        // 首次配置：写入总预算与币种，零余额允许存在。
        HttpResponse<String> first = putBudget(teamId, ownerSession,
                budgetBody("5000.00", "CNY"));
        assertThat(first.statusCode()).isEqualTo(200);
        JsonNode firstData = successData(first);
        assertThat(firstData.path("currency").asText()).isEqualTo("CNY");
        assertThat(firstData.path("totalBudget").decimalValue()).isEqualByComparingTo("5000.00");
        assertThat(firstData.path("confirmedExpense").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(firstData.path("occupiedBudget").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(firstData.path("availableBudget").decimalValue()).isEqualByComparingTo("5000.00");

        // 随后读取可回查到同一额度与币种。
        JsonNode read = successData(get("/api/v1/teams/" + teamId + "/budget", ownerSession));
        assertThat(read.path("currency").asText()).isEqualTo("CNY");
        assertThat(read.path("totalBudget").decimalValue()).isEqualByComparingTo("5000.00");

        // 后续配置不提供币种时沿用已固定币种。
        HttpResponse<String> second = putBudget(teamId, ownerSession,
                budgetBody("6000.00", null));
        assertThat(second.statusCode()).isEqualTo(200);
        JsonNode secondData = successData(second);
        assertThat(secondData.path("currency").asText()).isEqualTo("CNY");
        assertThat(secondData.path("totalBudget").decimalValue()).isEqualByComparingTo("6000.00");

        JsonNode reread = successData(get("/api/v1/teams/" + teamId + "/budget", ownerSession));
        assertThat(reread.path("totalBudget").decimalValue()).isEqualByComparingTo("6000.00");
        assertThat(reread.path("currency").asText()).isEqualTo("CNY");
    }

    @Test
    void firstConfigurationRequiresUsableCurrency() throws Exception {
        Long ownerId = register("config-owner-b");
        Long teamId = newTeam("配置团队B", ownerId).getId();
        String ownerSession = login("config-owner-b");

        // 首次配置缺少币种：拒绝且不落任何预算记录。
        assertError(putBudget(teamId, ownerSession, budgetBody("1000.00", null)), 400, "INVALID_INPUT");
        assertNoBudget(teamId);

        // 币种格式不可用：同样拒绝。
        assertError(putBudget(teamId, ownerSession, budgetBody("1000.00", "CN")), 400, "INVALID_INPUT");
        assertNoBudget(teamId);
    }

    @Test
    void reducingBelowConfirmedExpenseAndOccupiedBudgetIsRejected() throws Exception {
        Long ownerId = register("config-owner-c");
        Long teamId = newTeam("配置团队C", ownerId).getId();
        insertBudget(teamId, "CNY", "1000.00", "200.00", "300.00");
        String ownerSession = login("config-owner-c");

        // 下限为已确认支出与已占用预算之和 500.00；再低一分即拒绝。
        assertError(putBudget(teamId, ownerSession, budgetBody("499.99", null)),
                409, "BUDGET_LIMIT_TOO_LOW");
        assertBudget(teamId, "1000.00", "200.00", "300.00");

        // 恰等于下限允许，可用预算归零。
        HttpResponse<String> atFloor = putBudget(teamId, ownerSession, budgetBody("500.00", null));
        assertThat(atFloor.statusCode()).isEqualTo(200);
        assertThat(successData(atFloor).path("availableBudget").decimalValue()).isEqualByComparingTo("0.00");
        assertBudget(teamId, "500.00", "200.00", "300.00");
    }

    @Test
    void changingEstablishedCurrencyIsRejected() throws Exception {
        Long ownerId = register("config-owner-d");
        Long teamId = newTeam("配置团队D", ownerId).getId();
        insertBudget(teamId, "CNY", "1000.00", "200.00", "300.00");
        String ownerSession = login("config-owner-d");

        // 已固定币种不能被改写。
        assertError(putBudget(teamId, ownerSession, budgetBody("1000.00", "HKD")),
                409, "CURRENCY_MISMATCH");
        Map<String, Object> unchanged = budgetRow(teamId);
        assertThat((String) unchanged.get("currency")).isEqualTo("CNY");
        assertThat((BigDecimal) unchanged.get("total_budget")).isEqualByComparingTo("1000.00");

        // 重复提交原币种属于合法配置，不视为改写。
        HttpResponse<String> sameCurrency = putBudget(teamId, ownerSession, budgetBody("1000.00", "CNY"));
        assertThat(sameCurrency.statusCode()).isEqualTo(200);
        assertThat(successData(sameCurrency).path("currency").asText()).isEqualTo("CNY");
    }

    @Test
    void ordinaryMemberAndForeignOwnerCannotConfigureBudget() throws Exception {
        Long ownerId = register("config-owner-e");
        Long memberId = register("config-member-e");
        Long foreignOwnerId = register("config-owner-f");
        Team team = newTeam("配置团队E", ownerId);
        newTeam("配置团队F", foreignOwnerId);
        insertMembership(team.getId(), memberId, TeamMembershipStatus.ACTIVE);
        String memberSession = login("config-member-e");
        String foreignOwnerSession = login("config-owner-f");

        // 普通成员首次配置即被拒绝，且不落预算记录。
        assertError(putBudget(team.getId(), memberSession, budgetBody("800.00", "CNY")),
                403, "FORBIDDEN");
        assertNoBudget(team.getId());

        // 已配置后成员仍不能修改。
        insertBudget(team.getId(), "CNY", "1000.00", "200.00", "300.00");
        assertError(putBudget(team.getId(), memberSession, budgetBody("1200.00", null)),
                403, "FORBIDDEN");
        assertBudget(team.getId(), "1000.00", "200.00", "300.00");

        // 其他团队负责人看不到目标团队，按团队范围拒绝。
        assertError(putBudget(team.getId(), foreignOwnerSession, budgetBody("9999.00", null)),
                404, "TEAM_NOT_FOUND");
        assertBudget(team.getId(), "1000.00", "200.00", "300.00");

        // 未登录修改被拒绝。
        assertError(putBudget(team.getId(), null, budgetBody("9999.00", null)),
                401, "AUTH_REQUIRED");
        assertBudget(team.getId(), "1000.00", "200.00", "300.00");
    }

    @Test
    void amountOutsideConfiguredPrecisionIsRejected() throws Exception {
        Long ownerId = register("config-owner-g");
        Long teamId = newTeam("配置团队G", ownerId).getId();
        insertBudget(teamId, "CNY", "1000.00", "200.00", "300.00");
        String ownerSession = login("config-owner-g");

        // 负数、缺失与超过两位小数都不是可用金额，统一 422 且不改动原有数据。
        assertError(putBudget(teamId, ownerSession, budgetBody("-1.00", null)), 422, "INVALID_AMOUNT");
        assertError(putBudget(teamId, ownerSession, budgetBody(null, null)), 422, "INVALID_AMOUNT");
        assertError(putBudget(teamId, ownerSession, budgetBody("1200.001", null)), 422, "INVALID_AMOUNT");
        assertBudget(teamId, "1000.00", "200.00", "300.00");
    }

    private Map<String, Object> budgetBody(String totalBudget, String currency) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (totalBudget != null) {
            body.put("totalBudget", new BigDecimal(totalBudget));
        }
        if (currency != null) {
            body.put("currency", currency);
        }
        return body;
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

    private Map<String, Object> budgetRow(Long teamId) {
        return jdbcTemplate.queryForMap(
                "SELECT currency, total_budget, confirmed_expense, occupied_budget FROM team_budget WHERE team_id = ?",
                teamId);
    }

    private void assertBudget(Long teamId, String total, String confirmed, String occupied) {
        Map<String, Object> row = budgetRow(teamId);
        assertThat((BigDecimal) row.get("total_budget")).isEqualByComparingTo(total);
        assertThat((BigDecimal) row.get("confirmed_expense")).isEqualByComparingTo(confirmed);
        assertThat((BigDecimal) row.get("occupied_budget")).isEqualByComparingTo(occupied);
    }

    private void assertNoBudget(Long teamId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM team_budget WHERE team_id = ?", Integer.class, teamId);
        assertThat(count).isZero();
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

    private HttpResponse<String> putBudget(Long teamId, String sessionId, Map<String, Object> body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(url("/api/v1/teams/" + teamId + "/budget")))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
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
