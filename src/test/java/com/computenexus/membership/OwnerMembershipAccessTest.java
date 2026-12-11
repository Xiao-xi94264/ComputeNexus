package com.computenexus.membership;

import com.computenexus.domain.Account;
import com.computenexus.domain.Team;
import com.computenexus.domain.TeamMembershipStatus;
import com.computenexus.service.AccountService;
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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 团队成员管理门禁的集成验收测试，对应团队成员 01 票。
 *
 * <p>身份一律来自真实登录取得的会话 Cookie，数据一律是真实 H2 + Flyway 迁移后的持久化记录。
 * 成员增删处理器尚未实现，因此通过 {@link MembershipGateTestController} 这条测试入口发起
 * 「成员管理操作」的 HTTP 请求，验收门禁的放行与拒绝；同时复用正式的团队负责人验证入口
 * {@code GET /api/v1/teams/{teamId}/owner-check} 交叉核对同一判定。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(MembershipGateTestController.class)
class OwnerMembershipAccessTest {

    private static final String PASSWORD = "S3cret!Pass";

    private static final String MEMBERSHIP_SNAPSHOT_SQL =
            "SELECT id, team_id, account_id, status FROM team_membership ORDER BY id";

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

    private final HttpClient httpClient = HttpClient.newHttpClient();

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
    void ownerOfThatTeamPassesWithoutAnyActiveMembershipRecord() throws Exception {
        Long ownerId = register("owner-lin");
        Long targetId = register("target-wang");
        Team team = newTeam("团队A", ownerId);

        // 负责人本身没有成员关系记录：负责人身份独立于成员关系。
        assertThat(membershipCount(team.getId(), ownerId)).isZero();

        String ownerSession = login("owner-lin");
        HttpResponse<String> response = manageMembership(team.getId(), ownerSession, targetId);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        assertThat(body.path("data").path("teamId").asLong()).isEqualTo(team.getId());
        assertThat(body.path("data").path("managerAccountId").asLong()).isEqualTo(ownerId);
        assertThat(body.path("data").path("targetAccountId").asLong()).isEqualTo(targetId);

        // 门禁只做判定：不新增负责人成员关系，也不为目标账号建立成员关系。
        assertThat(membershipCount(team.getId(), ownerId)).isZero();
        assertThat(membershipRows()).isEmpty();

        // 复用的 HTTP 验证入口对同一身份给出相同结论。
        assertThat(ownerCheck(team.getId(), ownerSession).statusCode()).isEqualTo(200);
    }

    @Test
    void activeMemberOfThatTeamIsRejectedAndRelationshipUnchanged() throws Exception {
        Long ownerId = register("owner-qian");
        Long memberId = register("member-sun");
        Team team = newTeam("团队A", ownerId);
        insertMembership(team.getId(), memberId, TeamMembershipStatus.ACTIVE);
        List<Map<String, Object>> before = membershipRows();

        HttpResponse<String> response = manageMembership(team.getId(), login("member-sun"), ownerId);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("403");
        // 拒绝后成员关系保持原值：仍是该团队的有效成员，既没有改状态也没有新增记录。
        assertThat(membershipRows()).isEqualTo(before);
        assertThat(membershipStatus(team.getId(), memberId)).isEqualTo(TeamMembershipStatus.ACTIVE.name());
    }

    @Test
    void accountWithOnlyPlatformAdminFlagIsRejected() throws Exception {
        Long ownerId = register("owner-zhou");
        Long adminId = register("platform-admin");
        markAdmin(adminId);
        Team team = newTeam("团队A", ownerId);
        List<Map<String, Object>> before = membershipRows();

        HttpResponse<String> response = manageMembership(team.getId(), login("platform-admin"), ownerId);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("403");
        assertThat(membershipRows()).isEqualTo(before);

        // 拒绝源于「不是该团队负责人」，管理员标记本身已写入真实库：
        // 管理员身份的校验（requireAdmin）与团队负责人判定互相独立。
        Account admin = accountService.findById(adminId).orElseThrow();
        assertThat(admin.isAdmin()).isTrue();
        assertThat(ownerCheck(team.getId(), login("platform-admin")).statusCode()).isEqualTo(403);
    }

    @Test
    void ownerOfAnotherTeamIsRejectedAndRelationshipUnchanged() throws Exception {
        Long ownerA = register("owner-a");
        Long ownerB = register("owner-b");
        Long memberId = register("member-m");
        Team teamA = newTeam("团队A", ownerA);
        Team teamB = newTeam("团队B", ownerB);
        insertMembership(teamA.getId(), memberId, TeamMembershipStatus.ACTIVE);
        List<Map<String, Object>> before = membershipRows();

        HttpResponse<String> response = manageMembership(teamA.getId(), login("owner-b"), memberId);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("403");
        assertThat(ownerCheck(teamA.getId(), login("owner-b")).statusCode()).isEqualTo(403);
        assertThat(membershipRows()).isEqualTo(before);

        // 同一位负责人在自己负责的团队上照常放行，说明拒绝源于目标团队归属而不是账号本身。
        assertThat(manageMembership(teamB.getId(), login("owner-b"), memberId).statusCode()).isEqualTo(200);
        assertThat(membershipRows()).isEqualTo(before);
    }

    @Test
    void requestWithoutValidSessionIsRejected() throws Exception {
        Long ownerId = register("owner-wu");
        Long memberId = register("member-zheng");
        Team team = newTeam("团队A", ownerId);
        insertMembership(team.getId(), memberId, TeamMembershipStatus.ACTIVE);
        List<Map<String, Object>> before = membershipRows();

        // 无会话。
        HttpResponse<String> anonymous = manageMembership(team.getId(), null, memberId);
        assertThat(anonymous.statusCode()).isEqualTo(401);
        JsonNode anonymousBody = objectMapper.readTree(anonymous.body());
        assertThat(anonymousBody.path("code").asText()).isEqualTo("401");
        assertThat(anonymousBody.path("data").isNull()).isTrue();

        // 无效会话 Cookie。
        HttpResponse<String> invalid = manageMembership(team.getId(), "00000000000000000000000000000000", memberId);
        assertThat(invalid.statusCode()).isEqualTo(401);

        // 身份只来自服务端会话：普通成员带请求头自报负责人编号不能冒充负责人。
        HttpResponse<String> forged = manageMembership(team.getId(), login("member-zheng"), memberId,
                Map.of("X-Account-Id", String.valueOf(ownerId), "accountId", String.valueOf(ownerId)));
        assertThat(forged.statusCode()).isEqualTo(403);

        assertThat(membershipRows()).isEqualTo(before);
    }

    @Test
    void unknownTeamIsRejectedWithoutRevealingWhetherItExists() throws Exception {
        Long ownerId = register("owner-feng");
        Long targetId = register("target-chen");
        newTeam("团队A", ownerId);

        HttpResponse<String> response = manageMembership(999_999L, login("owner-feng"), targetId);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(membershipRows()).isEmpty();
    }

    private Long register(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/register")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("id").asLong();
    }

    private Team newTeam(String name, Long ownerAccountId) {
        return teamService.initializeTeam(name, ownerAccountId);
    }

    /**
     * 管理员标记写入真实测试数据库；正式种子数据由 foundation/06 票负责。
     */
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

    private String membershipStatus(Long teamId, Long accountId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM team_membership WHERE team_id = ? AND account_id = ?",
                String.class, teamId, accountId);
    }

    /**
     * 成员关系的完整快照，用于断言拒绝前后数据库保持原值。
     */
    private List<Map<String, Object>> membershipRows() {
        return jdbcTemplate.queryForList(MEMBERSHIP_SNAPSHOT_SQL);
    }

    private String login(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/login")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        String sessionId = extractSessionId(response);
        assertThat(sessionId).isNotBlank();
        return sessionId;
    }

    private HttpResponse<String> manageMembership(Long teamId, String sessionId, Long targetAccountId)
            throws Exception {
        return manageMembership(teamId, sessionId, targetAccountId, Map.of());
    }

    private HttpResponse<String> manageMembership(Long teamId, String sessionId, Long targetAccountId,
                                                  Map<String, String> extraHeaders) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("targetAccountId", targetAccountId));
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(url("/api/v1/test/teams/" + teamId + "/membership-management")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        extraHeaders.forEach(builder::header);
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> ownerCheck(Long teamId, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create(url("/api/v1/teams/" + teamId + "/owner-check"))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String extractSessionId(HttpResponse<String> response) {
        List<String> setCookies = response.headers().allValues("set-cookie");
        for (String cookie : setCookies) {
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
