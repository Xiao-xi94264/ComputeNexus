package com.computenexus.budget;

import com.computenexus.domain.Team;
import com.computenexus.service.TeamService;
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
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 04 票验收：向已添加成员展示实时可用预算。
 *
 * <p>本票以跨模块验收为主，业务证据全部取自正式入口与库内状态：注册、登录取得真实会话，
 * 负责人在 {@code POST /api/v1/teams/{teamId}/members} 按唯一用户名直接添加成员，
 * 随后<b>同一个</b>普通账号会话调用 {@code GET /api/v1/teams/{teamId}/budget}。
 *
 * <p>团队总预算通过正式 {@code PUT /api/v1/teams/{teamId}/budget} 写入。团队本身按既有
 * {@link TeamService} 初始化（地基 04 票无 HTTP 入口），已确认支出与已占用预算按迁移后的
 * 表结构直接准备——写入这两项的审批、结算入口分别属于算力申请与费用登记规格，不在本票范围。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MemberAvailableBudgetTest {

    /** 成员可见视图的字段集合：只允许币种与可用预算。 */
    private static final Set<String> MEMBER_FIELDS = Set.of("currency", "availableBudget");

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TeamService teamService;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private AccountSessionFixture accounts;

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

    @BeforeEach
    void setUpFixture() {
        accounts = new AccountSessionFixture(port, objectMapper);
    }

    @Test
    void memberAddedByOwnerReadsOnlyCurrencyAndAvailableBudget() throws Exception {
        Long ownerId = accounts.register("member-budget-owner-a");
        Long memberId = accounts.register("member-budget-member-a");
        Team team = teamService.initializeTeam("可用预算团队A", ownerId);

        String ownerSession = accounts.login("member-budget-owner-a");
        // 先登录，再加入团队：加入前后必须复用同一个会话，才能证明权限来自实时成员关系。
        String memberSession = accounts.login("member-budget-member-a");

        // 负责人用正式配置入口建立团队总预算：首次配置携带币种。
        HttpResponse<String> configure = putTotalBudget(team.getId(), ownerSession, "CNY", "1000.00");
        assertThat(configure.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(configure.body()).path("code").asText()).isEqualTo("0");

        // 非零的已占用预算与已确认支出按表结构直接准备。
        jdbcTemplate.update("UPDATE team_budget SET confirmed_expense = ?, occupied_budget = ? WHERE team_id = ?",
                new BigDecimal("200.00"), new BigDecimal("300.00"), team.getId());

        // 加入前：同一普通账号会话看不到该团队预算，且库内没有有效成员关系。
        assertError(get("/api/v1/teams/" + team.getId() + "/budget", memberSession), 404, "TEAM_NOT_FOUND");
        assertThat(activeMembershipCount(team.getId(), memberId)).isZero();

        // 负责人按唯一用户名直接添加该账号。
        HttpResponse<String> addition = postMember(team.getId(), ownerSession, "member-budget-member-a");
        assertThat(addition.statusCode()).isEqualTo(201);
        JsonNode additionBody = objectMapper.readTree(addition.body());
        assertThat(additionBody.path("code").asText()).isEqualTo("0");
        JsonNode additionData = additionBody.path("data");
        assertThat(additionData.path("teamId").asLong()).isEqualTo(team.getId());
        assertThat(additionData.path("accountId").asLong()).isEqualTo(memberId);
        assertThat(additionData.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(activeMembershipCount(team.getId(), memberId)).isEqualTo(1);

        // 同一个普通账号会话读取所属团队预算：仅币种与可用预算。
        HttpResponse<String> memberRead = get("/api/v1/teams/" + team.getId() + "/budget", memberSession);
        assertThat(memberRead.statusCode()).isEqualTo(200);
        JsonNode memberBody = objectMapper.readTree(memberRead.body());
        assertThat(memberBody.path("code").asText()).isEqualTo("0");
        JsonNode memberData = memberBody.path("data");
        assertThat(fieldNamesOf(memberData)).isEqualTo(MEMBER_FIELDS);
        assertThat(memberData.path("currency").asText()).isEqualTo("CNY");
        assertThat(memberData.path("availableBudget").decimalValue()).isEqualByComparingTo("500.00");
        assertNoOwnerOnlyFields(memberData);

        // 可用预算等于团队总预算减去已确认支出与已占用预算，并与库内取值一致。
        BigDecimal stored = availableBudgetInDatabase(team.getId());
        assertThat(stored).isEqualByComparingTo("500.00");
        assertThat(memberData.path("availableBudget").decimalValue()).isEqualByComparingTo(stored);

        // 同一团队的负责人仍取得完整预算字段，证明裁剪只发生在成员视图。
        HttpResponse<String> ownerRead = get("/api/v1/teams/" + team.getId() + "/budget", ownerSession);
        assertThat(ownerRead.statusCode()).isEqualTo(200);
        JsonNode ownerData = objectMapper.readTree(ownerRead.body()).path("data");
        assertThat(ownerData.path("totalBudget").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(ownerData.path("confirmedExpense").decimalValue()).isEqualByComparingTo("200.00");
        assertThat(ownerData.path("occupiedBudget").decimalValue()).isEqualByComparingTo("300.00");
        assertThat(ownerData.path("availableBudget").decimalValue()).isEqualByComparingTo("500.00");
        assertThat(fieldNamesOf(ownerData)).containsExactlyInAnyOrder(
                "currency", "totalBudget", "confirmedExpense", "occupiedBudget", "availableBudget");
    }

    @Test
    void memberSeesLiveAvailableBudgetWithTheSameSession() throws Exception {
        Long ownerId = accounts.register("member-budget-owner-b");
        accounts.register("member-budget-member-b");
        Team team = teamService.initializeTeam("可用预算团队B", ownerId);

        String ownerSession = accounts.login("member-budget-owner-b");
        String memberSession = accounts.login("member-budget-member-b");

        assertThat(putTotalBudget(team.getId(), ownerSession, "CNY", "1000.00").statusCode()).isEqualTo(200);
        jdbcTemplate.update("UPDATE team_budget SET confirmed_expense = ?, occupied_budget = ? WHERE team_id = ?",
                new BigDecimal("250.00"), new BigDecimal("150.00"), team.getId());

        assertThat(postMember(team.getId(), ownerSession, "member-budget-member-b").statusCode()).isEqualTo(201);

        HttpResponse<String> firstRead = get("/api/v1/teams/" + team.getId() + "/budget", memberSession);
        assertThat(firstRead.statusCode()).isEqualTo(200);
        JsonNode firstData = objectMapper.readTree(firstRead.body()).path("data");
        assertThat(fieldNamesOf(firstData)).isEqualTo(MEMBER_FIELDS);
        assertThat(firstData.path("availableBudget").decimalValue()).isEqualByComparingTo("600.00");

        // 负责人提高团队总预算后，成员用同一个会话再次读取即得到最新可用预算。
        assertThat(putTotalBudget(team.getId(), ownerSession, "CNY", "1200.00").statusCode()).isEqualTo(200);

        HttpResponse<String> secondRead = get("/api/v1/teams/" + team.getId() + "/budget", memberSession);
        assertThat(secondRead.statusCode()).isEqualTo(200);
        JsonNode secondData = objectMapper.readTree(secondRead.body()).path("data");
        assertThat(fieldNamesOf(secondData)).isEqualTo(MEMBER_FIELDS);
        assertThat(secondData.path("availableBudget").decimalValue()).isEqualByComparingTo("800.00");

        BigDecimal stored = availableBudgetInDatabase(team.getId());
        assertThat(stored).isEqualByComparingTo("800.00");
    }

    /**
     * 按词汇表口径从库内取值：团队总预算减已确认支出与已占用预算。
     */
    private BigDecimal availableBudgetInDatabase(Long teamId) {
        return jdbcTemplate.queryForObject(
                "SELECT total_budget - confirmed_expense - occupied_budget FROM team_budget WHERE team_id = ?",
                BigDecimal.class, teamId);
    }

    private Set<String> fieldNamesOf(JsonNode data) {
        Set<String> names = new LinkedHashSet<>();
        data.fieldNames().forEachRemaining(names::add);
        return names;
    }

    /**
     * 成员响应不得夹带负责人可见的金额来源：三个金额字段与字段集合断言互为印证。
     */
    private void assertNoOwnerOnlyFields(JsonNode memberData) {
        for (String ownerOnly : new String[] {"totalBudget", "confirmedExpense", "occupiedBudget"}) {
            assertThat(memberData.has(ownerOnly)).as("成员响应不应含 " + ownerOnly).isFalse();
        }
        assertThat(memberData.path("currency").isValueNode()).isTrue();
        assertThat(memberData.path("availableBudget").isNumber()).isTrue();
    }

    private int activeMembershipCount(Long teamId, Long accountId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM team_membership WHERE team_id = ? AND account_id = ? AND status = 'ACTIVE'",
                Integer.class, teamId, accountId);
        return count == null ? 0 : count;
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).as("HTTP 状态").isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).as("错误码").isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private HttpResponse<String> postMember(Long teamId, String sessionId, String username) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(accounts.url("/api/v1/teams/" + teamId + "/members")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(Map.of("username", username))));
        builder.header("Cookie", "JSESSIONID=" + sessionId);
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> putTotalBudget(Long teamId, String sessionId, String currency, String total)
            throws Exception {
        Map<String, Object> body = Map.of("totalBudget", new BigDecimal(total), "currency", currency);
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(accounts.url("/api/v1/teams/" + teamId + "/budget")))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        builder.header("Cookie", "JSESSIONID=" + sessionId);
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(accounts.url(path))).GET()
                .header("Cookie", "JSESSIONID=" + sessionId);
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
