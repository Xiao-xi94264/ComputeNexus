package com.computenexus.membership;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import com.computenexus.domain.Team;
import com.computenexus.domain.TeamMembershipStatus;
import com.computenexus.service.AccountService;
import com.computenexus.service.CurrentAccountService;
import com.computenexus.service.TeamMembershipAccessService;
import com.computenexus.service.TeamService;
import com.computenexus.support.AccountSessionFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 团队成员管理权限的集成验收测试，对应团队成员 01 票。
 *
 * <p>身份一律来自真实登录取得的会话 Cookie，团队与成员关系一律是真实 H2 + Flyway 迁移后的持久化记录。
 * 成员增删处理器由后续票实现，本票的验收入口有两个：
 * <ol>
 *   <li>HTTP：{@code GET /api/v1/teams/{teamId}/owner-check}。该入口直接复用本票的成员管理权限入口，
 *       因此它的 200 / 401 / 403 就是成员管理操作的判定结果。</li>
 *   <li>Java：{@link TeamMembershipAccessService#requireMemberManagementOwner}，用带会话的服务端请求直接调用。</li>
 * </ol>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OwnerMembershipAccessTest {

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

    @Autowired
    private TeamMembershipAccessService teamMembershipAccessService;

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
    void ownerOfThatTeamPassesWithoutAnyActiveMembershipRecord() throws Exception {
        Long ownerId = accounts.register("owner-lin");
        Team team = newTeam("团队A", ownerId);

        // 负责人本身没有成员关系记录：负责人身份独立于成员关系。
        assertThat(membershipCount(team.getId(), ownerId)).isZero();

        // HTTP 验证入口放行，并返回最小 Result。
        HttpResponse<String> response = ownerCheck(team.getId(), accounts.login("owner-lin"), null);
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        assertThat(body.path("data").path("teamId").asLong()).isEqualTo(team.getId());

        // Java 入口返回通过校验的当前账号，供上层记录操作人。
        Account manager = teamMembershipAccessService.requireMemberManagementOwner(
                team.getId(), requestWithSessionOf(ownerId));
        assertThat(manager.getId()).isEqualTo(ownerId);

        // 校验只做判定：不新增负责人成员关系，也不写入任何其他记录。
        assertThat(membershipRows()).isEmpty();
    }

    @Test
    void activeMemberOfThatTeamIsRejectedAndRelationshipUnchanged() throws Exception {
        Long ownerId = accounts.register("owner-qian");
        Long memberId = accounts.register("member-sun");
        Team team = newTeam("团队A", ownerId);
        insertMembership(team.getId(), memberId, TeamMembershipStatus.ACTIVE);
        List<Map<String, Object>> before = membershipRows();

        HttpResponse<String> response = ownerCheck(team.getId(), accounts.login("member-sun"), null);
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("403");

        // 同一拒绝在 Java 入口上表现为 403 业务异常。
        assertThatThrownBy(() -> teamMembershipAccessService.requireMemberManagementOwner(
                team.getId(), requestWithSessionOf(memberId)))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // 拒绝路径不写库：成员关系仍是该团队的有效成员，既没改状态也没新增记录。
        assertThat(membershipRows()).isEqualTo(before);
        assertThat(membershipStatusOf(team.getId(), memberId)).isEqualTo(TeamMembershipStatus.ACTIVE);
    }

    @Test
    void accountWithOnlyPlatformAdminFlagIsRejected() throws Exception {
        Long ownerId = accounts.register("owner-zhou");
        Long adminId = accounts.register("platform-admin");
        markAdmin(adminId);
        Team team = newTeam("团队A", ownerId);
        List<Map<String, Object>> before = membershipRows();

        HttpResponse<String> response = ownerCheck(team.getId(), accounts.login("platform-admin"), null);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("403");

        // 管理员标记确实已写入真实库；拒绝的原因是「不是该团队的负责人」，而不是账号不存在或未登录。
        Account admin = accountService.findById(adminId).orElseThrow();
        assertThat(admin.isAdmin()).isTrue();
        assertThat(membershipRows()).isEqualTo(before);
    }

    @Test
    void ownerOfAnotherTeamIsRejectedAndRelationshipUnchanged() throws Exception {
        Long ownerA = accounts.register("owner-a");
        Long ownerB = accounts.register("owner-b");
        Long memberId = accounts.register("member-m");
        Team teamA = newTeam("团队A", ownerA);
        Team teamB = newTeam("团队B", ownerB);
        insertMembership(teamA.getId(), memberId, TeamMembershipStatus.ACTIVE);
        List<Map<String, Object>> before = membershipRows();

        HttpResponse<String> response = ownerCheck(teamA.getId(), accounts.login("owner-b"), null);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("403");
        assertThat(membershipRows()).isEqualTo(before);

        // 同一位负责人在自己负责的团队上照常放行，说明拒绝源于目标团队归属而不是账号本身。
        assertThat(ownerCheck(teamB.getId(), accounts.login("owner-b"), null).statusCode()).isEqualTo(200);
        assertThat(membershipRows()).isEqualTo(before);
    }

    @Test
    void requestWithoutValidSessionIsRejected() throws Exception {
        Long ownerId = accounts.register("owner-wu");
        Long memberId = accounts.register("member-zheng");
        Team team = newTeam("团队A", ownerId);
        insertMembership(team.getId(), memberId, TeamMembershipStatus.ACTIVE);
        List<Map<String, Object>> before = membershipRows();

        // 无会话 Cookie。
        HttpResponse<String> anonymous = ownerCheck(team.getId(), null, null);
        assertThat(anonymous.statusCode()).isEqualTo(401);
        JsonNode anonymousBody = objectMapper.readTree(anonymous.body());
        assertThat(anonymousBody.path("code").asText()).isEqualTo("401");
        assertThat(anonymousBody.path("data").isNull()).isTrue();

        // 无效会话 Cookie。
        HttpResponse<String> invalid = ownerCheck(team.getId(), "00000000000000000000000000000000", null);
        assertThat(invalid.statusCode()).isEqualTo(401);

        // 身份只来自服务端会话：普通成员带请求头自报负责人编号不能冒充负责人。
        HttpResponse<String> forged = ownerCheck(team.getId(), accounts.login("member-zheng"),
                Map.of("X-Account-Id", String.valueOf(ownerId), "accountId", String.valueOf(ownerId)));
        assertThat(forged.statusCode()).isEqualTo(403);

        assertThat(membershipRows()).isEqualTo(before);
    }

    @Test
    void unknownTeamIsRejectedWithoutRevealingWhetherItExists() throws Exception {
        Long ownerId = accounts.register("owner-feng");
        newTeam("团队A", ownerId);

        // 沿用 05 的口径：不存在的团队与「不是该团队负责人」返回同一个 403，避免用响应区分团队是否存在。
        HttpResponse<String> response = ownerCheck(999_999L, accounts.login("owner-feng"), null);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(membershipRows()).isEmpty();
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

    private TeamMembershipStatus membershipStatusOf(Long teamId, Long accountId) {
        String status = jdbcTemplate.queryForObject(
                "SELECT status FROM team_membership WHERE team_id = ? AND account_id = ?",
                String.class, teamId, accountId);
        return TeamMembershipStatus.valueOf(status);
    }

    /**
     * 成员关系的完整快照，用于断言拒绝前后数据库保持原值。
     */
    private List<Map<String, Object>> membershipRows() {
        return jdbcTemplate.queryForList(MEMBERSHIP_SNAPSHOT_SQL);
    }

    /**
     * 构造带服务端会话的请求，供直接调用权限入口使用；会话里只放账号编号，与真实登录一致。
     */
    private HttpServletRequest requestWithSessionOf(Long accountId) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(CurrentAccountService.SESSION_ACCOUNT_ID, accountId);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(session);
        return request;
    }

    private HttpResponse<String> ownerCheck(Long teamId, String sessionId, Map<String, String> extraHeaders)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create(accounts.url("/api/v1/teams/" + teamId + "/owner-check"))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        if (extraHeaders != null) {
            extraHeaders.forEach(builder::header);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
