package com.computenexus.membership;

import com.computenexus.domain.Account;
import com.computenexus.domain.Team;
import com.computenexus.domain.TeamMembershipStatus;
import com.computenexus.service.AccountService;
import com.computenexus.service.TeamService;
import com.computenexus.support.AccountSessionFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 负责人按唯一用户名直接添加成员的集成验收测试，对应团队成员 02 票。
 *
 * <p>验收接缝是 HTTP：{@code POST /api/v1/teams/{teamId}/members}，请求体 {@code {"username": "..."}}。
 * 操作人身份来自真实登录会话，团队、账号与成员关系来自真实 H2 + Flyway 迁移后的持久化记录，
 * 断言只通过 HTTP 响应与数据库回查观察结果，不调用服务层内部方法。
 *
 * <p>本票只做直接添加：邀请、注册新账号与移除成员不在范围内。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DirectMemberAdditionTest {

    private static final String MEMBER_ADDITION_PATH = "/api/v1/teams/%d/members";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AccountService accountService;

    @Autowired
    private TeamService teamService;

    private AccountSessionFixture accounts;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeEach
    void createAccountSessionFixture() {
        accounts = new AccountSessionFixture(port, objectMapper);
    }

    /**
     * 共享 H2 内存库在测试类之间保留数据：按外键方向先清成员关系，再清团队与账号。
     */
    @BeforeEach
    @AfterEach
    void cleanMembershipTables() {
        jdbcTemplate.update("DELETE FROM team_membership");
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
    }

    @Test
    void ownerAddsRegisteredUnjoinedAccountByUsername() throws Exception {
        Long ownerId = accounts.register("owner-lin");
        Long targetId = accounts.register("target-lin");
        Team team = newTeam("团队A", ownerId);
        String ownerSession = accounts.login("owner-lin");

        // 用户名按注册判重的口径不区分大小写；请求里换成大写仍应定位到同一账号。
        HttpResponse<String> response = addMember(team.getId(), ownerSession, "TARGET-LIN");

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        JsonNode data = body.path("data");
        assertThat(data.path("id").asLong()).isPositive();
        assertThat(data.path("teamId").asLong()).isEqualTo(team.getId());
        assertThat(data.path("accountId").asLong()).isEqualTo(targetId);
        assertThat(data.path("username").asText()).isEqualTo("target-lin");
        assertThat(data.path("status").asText()).isEqualTo("ACTIVE");

        // 数据库里恰好一条 ACTIVE 关系，且返回的编号就是这条记录。
        assertThat(membershipCount(team.getId(), targetId)).isEqualTo(1);
        assertThat(membershipStatusOf(team.getId(), targetId)).isEqualTo(TeamMembershipStatus.ACTIVE);
        assertThat(membershipIdOf(team.getId(), targetId)).isEqualTo(data.path("id").asLong());
        assertThat(allMembershipRows()).hasSize(1);

        // 直接添加不创建新账号：账号数保持为负责人与目标账号两条。
        assertThat(accountCount()).isEqualTo(2);
    }

    @Test
    void unknownUsernameIsRejectedWithoutCreatingAccountOrMembership() throws Exception {
        Long ownerId = accounts.register("owner-qian");
        Team team = newTeam("团队A", ownerId);
        long accountsBefore = accountCount();

        HttpResponse<String> response = addMember(team.getId(), accounts.login("owner-qian"), "no-such-user");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("USER_NOT_FOUND");

        // 用户名不存在时既不注册新账号，也不留下成员关系。
        assertThat(accountCount()).isEqualTo(accountsBefore);
        assertThat(allMembershipRows()).isEmpty();
        assertThat(accountService.findById(ownerId)).isPresent();
    }

    @Test
    void repeatedAdditionReturnsExistingMembershipWithoutSecondRow() throws Exception {
        Long ownerId = accounts.register("owner-zhou");
        Long targetId = accounts.register("target-zhou");
        Team team = newTeam("团队A", ownerId);
        String ownerSession = accounts.login("owner-zhou");

        HttpResponse<String> first = addMember(team.getId(), ownerSession, "target-zhou");
        HttpResponse<String> second = addMember(team.getId(), ownerSession, "target-zhou");

        assertThat(first.statusCode()).isEqualTo(201);
        // 目标状态已达成：重复请求幂等返回同一条关系，而不是新增一条或报错。
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(second.body()).path("code").asText()).isEqualTo("0");
        assertThat(objectMapper.readTree(second.body()).path("data").path("id").asLong())
                .isEqualTo(objectMapper.readTree(first.body()).path("data").path("id").asLong());

        assertThat(membershipCount(team.getId(), targetId)).isEqualTo(1);
        assertThat(allMembershipRows()).hasSize(1);
    }

    @Test
    void activeMemberOfThatTeamCannotAdd() throws Exception {
        Long ownerId = accounts.register("owner-wu");
        Long memberId = accounts.register("member-wu");
        Long targetId = accounts.register("target-wu");
        Team team = newTeam("团队A", ownerId);
        insertMembership(team.getId(), memberId, TeamMembershipStatus.ACTIVE);

        HttpResponse<String> response = addMember(team.getId(), accounts.login("member-wu"), "target-wu");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("403");
        assertThat(membershipCount(team.getId(), targetId)).isZero();
        assertThat(allMembershipRows()).hasSize(1);
    }

    @Test
    void accountWithOnlyPlatformAdminFlagCannotAdd() throws Exception {
        Long ownerId = accounts.register("owner-sun");
        Long adminId = accounts.register("platform-admin");
        Long targetId = accounts.register("target-sun");
        markAdmin(adminId);
        Team team = newTeam("团队A", ownerId);

        HttpResponse<String> response = addMember(team.getId(), accounts.login("platform-admin"), "target-sun");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("403");
        assertThat(accountService.findById(adminId).orElseThrow().isAdmin()).isTrue();
        assertThat(membershipCount(team.getId(), targetId)).isZero();
        assertThat(allMembershipRows()).isEmpty();
    }

    @Test
    void ownerOfAnotherTeamCannotAdd() throws Exception {
        Long ownerA = accounts.register("owner-a");
        Long ownerB = accounts.register("owner-b");
        Long targetId = accounts.register("target-a");
        Team teamA = newTeam("团队A", ownerA);
        newTeam("团队B", ownerB);

        HttpResponse<String> response = addMember(teamA.getId(), accounts.login("owner-b"), "target-a");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(membershipCount(teamA.getId(), targetId)).isZero();
        assertThat(allMembershipRows()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = TeamMembershipStatus.class, names = {"LEFT", "REMOVED", "ACCOUNT_DISABLED"})
    void inactiveRelationIsRejectedAndKeepsItsStatus(TeamMembershipStatus inactiveStatus) throws Exception {
        Long ownerId = accounts.register("owner-zheng");
        Long targetId = accounts.register("target-zheng");
        Team team = newTeam("团队A", ownerId);
        insertMembership(team.getId(), targetId, inactiveStatus);

        HttpResponse<String> response = addMember(team.getId(), accounts.login("owner-zheng"), "target-zheng");

        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("409");
        // 三种失效状态都只能通过新邀请恢复；直接添加拒绝，且不改状态、不新增记录。
        assertThat(membershipStatusOf(team.getId(), targetId)).isEqualTo(inactiveStatus);
        assertThat(allMembershipRows()).hasSize(1);
    }

    @Test
    void blankUsernameIsRejectedWithoutWriting() throws Exception {
        Long ownerId = accounts.register("owner-feng");
        Team team = newTeam("团队A", ownerId);

        HttpResponse<String> response = addMember(team.getId(), accounts.login("owner-feng"), "   ");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("400");
        assertThat(allMembershipRows()).isEmpty();
    }

    @Test
    void requestWithoutValidSessionIsRejected() throws Exception {
        Long ownerId = accounts.register("owner-chen");
        Long targetId = accounts.register("target-chen");
        Team team = newTeam("团队A", ownerId);

        HttpResponse<String> response = addMember(team.getId(), null, "target-chen");

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("401");
        assertThat(membershipCount(team.getId(), targetId)).isZero();
    }

    private Team newTeam(String name, Long ownerAccountId) {
        return teamService.initializeTeam(name, ownerAccountId);
    }

    private void markAdmin(Long accountId) {
        jdbcTemplate.update("UPDATE account SET is_admin = TRUE WHERE id = ?", accountId);
    }

    private void insertMembership(Long teamId, Long accountId, TeamMembershipStatus status) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, ?)",
                teamId, accountId, status.name());
    }

    private int membershipCount(Long teamId, Long accountId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM team_membership WHERE team_id = ? AND account_id = ?",
                Integer.class, teamId, accountId);
        return count == null ? 0 : count;
    }

    private Long membershipIdOf(Long teamId, Long accountId) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM team_membership WHERE team_id = ? AND account_id = ?",
                Long.class, teamId, accountId);
    }

    private TeamMembershipStatus membershipStatusOf(Long teamId, Long accountId) {
        String status = jdbcTemplate.queryForObject(
                "SELECT status FROM team_membership WHERE team_id = ? AND account_id = ?",
                String.class, teamId, accountId);
        return TeamMembershipStatus.valueOf(status);
    }

    private long accountCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM account", Long.class);
        return count == null ? 0L : count;
    }

    private List<Map<String, Object>> allMembershipRows() {
        return jdbcTemplate.queryForList("SELECT id, team_id, account_id, status FROM team_membership ORDER BY id");
    }

    private HttpResponse<String> addMember(Long teamId, String sessionId, String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username));
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(accounts.url(MEMBER_ADDITION_PATH.formatted(teamId))))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
