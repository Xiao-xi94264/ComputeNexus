package com.computenexus.permission;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import com.computenexus.domain.Team;
import com.computenexus.domain.TeamMembershipStatus;
import com.computenexus.service.AccountService;
import com.computenexus.service.PermissionService;
import com.computenexus.service.TeamService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.catalina.Context;
import org.apache.catalina.Manager;
import org.apache.catalina.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.embedded.tomcat.TomcatWebServer;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 基础身份与团队权限集成验收测试，对应 05 票：登录、管理员及团队身份基础校验。
 * 使用 RANDOM_PORT 启动真实内嵌容器，身份一律通过真实登录取得的会话 Cookie 提供；
 * 数据库为真实 H2 + Flyway 迁移，管理员标记与团队成员关系按票面要求直接写入测试库。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PermissionCheckTest {

    private static final String PASSWORD = "S3cret!Pass";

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

    @Autowired
    private PermissionService permissionService;

    @Autowired
    private ServletWebServerApplicationContext serverContext;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    /**
     * 共享 H2 内存库在测试类之间保留数据：按外键方向先清成员关系，再清团队与账号。
     */
    @BeforeEach
    @AfterEach
    void cleanPermissionTables() {
        jdbcTemplate.update("DELETE FROM team_membership");
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
    }

    @Test
    void ownerCheckWithoutValidSessionReturnsUnauthorized() throws Exception {
        Long ownerId = register("owner-li");
        Long teamId = newTeam("团队A", ownerId).getId();

        // 无会话 Cookie。
        HttpResponse<String> anonymous = ownerCheck(teamId, null, null);
        assertThat(anonymous.statusCode()).isEqualTo(401);
        JsonNode anonymousBody = objectMapper.readTree(anonymous.body());
        assertThat(anonymousBody.path("code").asText()).isEqualTo("401");
        assertThat(anonymousBody.path("data").isNull()).isTrue();

        // 无效会话 Cookie：格式合法但容器内不存在该会话。
        HttpResponse<String> invalid = ownerCheck(teamId, "00000000000000000000000000000000", null);
        assertThat(invalid.statusCode()).isEqualTo(401);
        assertThat(objectMapper.readTree(invalid.body()).path("code").asText()).isEqualTo("401");

        // 失效会话：真实登录后由容器使会话过期。
        String sessionId = login("owner-li");
        expireSession(sessionId);
        HttpResponse<String> expired = ownerCheck(teamId, sessionId, null);
        assertThat(expired.statusCode()).isEqualTo(401);
        assertThat(objectMapper.readTree(expired.body()).path("code").asText()).isEqualTo("401");
    }

    @Test
    void sessionPointingToDeletedAccountIsRejected() throws Exception {
        Long ownerId = register("owner-zhang");
        Long vanishedId = register("vanished");
        Long teamId = newTeam("团队A", ownerId).getId();

        // 会话仍然有效，但会话指向的账号已被删除：按未登录处理。
        String sessionId = login("vanished");
        jdbcTemplate.update("DELETE FROM account WHERE id = ?", vanishedId);

        HttpResponse<String> response = ownerCheck(teamId, sessionId, null);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("401");
    }

    @Test
    void ownerCheckAllowsOnlyOwnerOfThatTeam() throws Exception {
        Long ownerA = register("owner-a");
        Long ownerB = register("owner-b");
        Long member = register("member-m");
        Team teamA = newTeam("团队A", ownerA);
        Team teamB = newTeam("团队B", ownerB);
        insertMembership(teamA.getId(), member, TeamMembershipStatus.ACTIVE);

        // 负责人访问本团队：200，返回最小 Result。
        HttpResponse<String> ownTeam = ownerCheck(teamA.getId(), login("owner-a"), null);
        assertThat(ownTeam.statusCode()).isEqualTo(200);
        JsonNode ownTeamBody = objectMapper.readTree(ownTeam.body());
        assertThat(ownTeamBody.path("code").asText()).isEqualTo("0");
        assertThat(ownTeamBody.path("data").path("teamId").asLong()).isEqualTo(teamA.getId());

        // 负责人访问其他团队：403。
        HttpResponse<String> otherTeam = ownerCheck(teamA.getId(), login("owner-b"), null);
        assertThat(otherTeam.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(otherTeam.body()).path("code").asText()).isEqualTo("403");

        // 有效成员访问所属团队的负责人验证入口：403，成员关系不授予负责人权限。
        HttpResponse<String> memberOnOwnTeam = ownerCheck(teamA.getId(), login("member-m"), null);
        assertThat(memberOnOwnTeam.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(memberOnOwnTeam.body()).path("code").asText()).isEqualTo("403");

        // 身份只来自会话：用请求头自带他人编号不能冒充负责人。
        String memberSession = login("member-m");
        HttpResponse<String> forged = ownerCheck(teamA.getId(), memberSession,
                Map.of("X-Account-Id", String.valueOf(ownerA), "accountId", String.valueOf(ownerA)));
        assertThat(forged.statusCode()).isEqualTo(403);

        assertThat(teamB.getId()).isNotNull();
    }

    @Test
    void adminPassesAdminCheckButIsNotTeamOwner() throws Exception {
        Long ownerId = register("owner-c");
        Long adminId = register("platform-admin");
        markAdmin(adminId);
        Team team = newTeam("团队C", ownerId);

        Account admin = accountService.findById(adminId).orElseThrow();
        Account owner = accountService.findById(ownerId).orElseThrow();

        // 管理员标记只影响管理员校验，不影响团队负责人校验。
        assertThat(permissionService.isAdmin(admin)).isTrue();
        assertThat(permissionService.isAdmin(owner)).isFalse();
        assertThat(permissionService.isTeamOwner(team.getId(), adminId)).isFalse();

        // 可复用的管理员校验：管理员放行，非管理员返回 403。
        permissionService.requireAdmin(admin);
        assertThatThrownBy(() -> permissionService.requireAdmin(owner))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // 仅有管理员身份的账号调用团队负责人验证入口仍被拒绝。
        HttpResponse<String> adminCheck = ownerCheck(team.getId(), login("platform-admin"), null);
        assertThat(adminCheck.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(adminCheck.body()).path("code").asText()).isEqualTo("403");

        // 负责人本身通过负责人校验；是否额外存在成员关系不影响结果。
        assertThat(permissionService.isTeamOwner(team.getId(), ownerId)).isTrue();
        assertThat(ownerCheck(team.getId(), login("owner-c"), null).statusCode()).isEqualTo(200);
    }

    @Test
    void activeMemberCheckRejectsInactiveAndOtherTeamRelationships() throws Exception {
        Long ownerId = register("owner-d");
        Long memberId = register("member-n");
        Team teamA = newTeam("团队A", ownerId);
        Team teamB = newTeam("团队B", ownerId);
        insertMembership(teamA.getId(), memberId, TeamMembershipStatus.ACTIVE);

        // 有效成员通过成员校验。
        assertThat(permissionService.isActiveMember(teamA.getId(), memberId)).isTrue();
        permissionService.requireActiveMember(teamA.getId(), memberId);

        // 同一账号在其他团队没有成员关系时被拒绝。
        assertThat(permissionService.isActiveMember(teamB.getId(), memberId)).isFalse();
        assertThatThrownBy(() -> permissionService.requireActiveMember(teamB.getId(), memberId))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // 负责人通过负责人校验，但不因负责人身份自动成为有效成员。
        assertThat(permissionService.isTeamOwner(teamA.getId(), ownerId)).isTrue();
        assertThat(permissionService.isActiveMember(teamA.getId(), ownerId)).isFalse();

        // 关系失效后不再通过成员校验：已退出、已移除、账号已禁用。
        for (TeamMembershipStatus inactive : List.of(TeamMembershipStatus.LEFT,
                TeamMembershipStatus.REMOVED, TeamMembershipStatus.ACCOUNT_DISABLED)) {
            jdbcTemplate.update("UPDATE team_membership SET status = ? WHERE team_id = ? AND account_id = ?",
                    inactive.name(), teamA.getId(), memberId);
            assertThat(permissionService.isActiveMember(teamA.getId(), memberId))
                    .as("状态 %s 不应通过成员校验", inactive)
                    .isFalse();
            assertThatThrownBy(() -> permissionService.requireActiveMember(teamA.getId(), memberId))
                    .isInstanceOf(BizException.class);
        }

        // 不存在的团队同样被拒绝。
        assertThat(permissionService.isActiveMember(999_999L, memberId)).isFalse();
        assertThat(permissionService.isTeamOwner(999_999L, ownerId)).isFalse();
    }

    @Test
    void membershipTableEnforcesUniquePairAndForeignKeys() throws Exception {
        Long ownerId = register("owner-e");
        Long memberId = register("member-o");
        Team team = newTeam("团队E", ownerId);
        insertMembership(team.getId(), memberId, TeamMembershipStatus.ACTIVE);

        // 同一团队与账号组合唯一。
        assertThatThrownBy(() -> insertMembership(team.getId(), memberId, TeamMembershipStatus.LEFT))
                .isInstanceOf(DataIntegrityViolationException.class);

        // 团队成员关系指向的团队与账号都必须存在。
        assertThatThrownBy(() -> insertMembership(999_999L, memberId, TeamMembershipStatus.ACTIVE))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertMembership(team.getId(), 999_999L, TeamMembershipStatus.ACTIVE))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void membershipRequiresExplicitStatus() throws Exception {
        Long ownerId = register("owner-f");
        Team team = newTeam("团队F", ownerId);

        // status 无默认值：漏写状态不能悄悄变成有效成员。
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO team_membership (team_id, account_id) VALUES (?, ?)", team.getId(), ownerId))
                .isInstanceOf(DataIntegrityViolationException.class);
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
     * 管理员标记写入真实测试数据库；正式种子数据由 06 票负责。
     */
    private void markAdmin(Long accountId) {
        jdbcTemplate.update("UPDATE account SET is_admin = TRUE WHERE id = ?", accountId);
    }

    private void insertMembership(Long teamId, Long accountId, TeamMembershipStatus status) {
        jdbcTemplate.update("INSERT INTO team_membership (team_id, account_id, status) VALUES (?, ?, ?)",
                teamId, accountId, status.name());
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

    private HttpResponse<String> ownerCheck(Long teamId, String sessionId, Map<String, String> extraHeaders)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create(url("/api/v1/teams/" + teamId + "/owner-check"))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        if (extraHeaders != null) {
            extraHeaders.forEach(builder::header);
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

    private void expireSession(String sessionId) throws Exception {
        TomcatWebServer webServer = (TomcatWebServer) serverContext.getWebServer();
        Context context = (Context) webServer.getTomcat().getHost().findChild("");
        Manager manager = context.getManager();
        Session session = manager.findSession(sessionId);
        assertThat(session).as("容器中应存在该会话").isNotNull();
        session.expire();
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
