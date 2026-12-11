package com.computenexus.seed;

import com.computenexus.service.FoundationSeedService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 基础种子数据集成验收测试，对应 06 票的三条验收标准：
 * 1. 以正式种子入口加载后，数据库联查可找到可登录账号、团队负责人关联和所属项目（含演示团队标记）。
 * 2. 用加载后的团队负责人账号真实登录，并带登录 Cookie 通过所属团队的负责人验证入口。
 * 3. 同一数据库再次调用种子入口，关键记录的数量与编号不变。
 *
 * 数据库为真实 H2 + Flyway 迁移；本类使用独立内存库，避免与其他测试类互相清表。
 * 所有数据都由正式种子入口写入，测试自身不直接 INSERT 账号、团队或项目。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:foundation-seed;DB_CLOSE_DELAY=-1;MODE=MySQL")
class FoundationSeedTest {

    private static final String DEMO_OWNER_USERNAME = "demo-owner";

    private static final String DEMO_MEMBER_USERNAME = "demo-member";

    private static final String DEMO_UNJOINED_USERNAME = "demo-unjoined";

    private static final String DEMO_ADMIN_USERNAME = "demo-admin";

    private static final String DEMO_TEAM_NAME = "演示团队";

    @LocalServerPort
    private int port;

    @Autowired
    private FoundationSeedService foundationSeedService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Test
    void seedLoadsLoginableAccountsOwnerLinkAndOwnedProjects() {
        foundationSeedService.load(SeedFixtures.DEMO_PASSWORD);

        // 负责人账号与团队负责人关联：一个团队，一条负责人关系。
        List<OwnerTeamRow> ownerTeams = jdbcTemplate.query("""
                        SELECT a.id AS owner_id, a.username, a.is_admin, a.password_hash,
                               t.id AS team_id, t.name AS team_name, t.owner_account_id,
                               t.simulated_business_data
                        FROM team t
                        JOIN account a ON a.id = t.owner_account_id
                        WHERE a.username = ?
                        """,
                (rs, rowNum) -> new OwnerTeamRow(
                        rs.getLong("owner_id"),
                        rs.getString("username"),
                        rs.getBoolean("is_admin"),
                        rs.getString("password_hash"),
                        rs.getLong("team_id"),
                        rs.getString("team_name"),
                        rs.getLong("owner_account_id"),
                        rs.getBoolean("simulated_business_data")),
                DEMO_OWNER_USERNAME);

        assertThat(ownerTeams).hasSize(1);
        OwnerTeamRow ownerTeam = ownerTeams.get(0);
        assertThat(ownerTeam.ownerUsername()).isEqualTo(DEMO_OWNER_USERNAME);
        // 平台管理员与团队负责人是独立身份。
        assertThat(ownerTeam.ownerIsAdmin()).isFalse();
        // 种子账号必须可登录：库里存的是 PasswordHasher 产出的哈希，而不是明文。
        assertThat(ownerTeam.ownerPasswordHash()).startsWith("pbkdf2sha256:");
        assertThat(ownerTeam.teamName()).isEqualTo(DEMO_TEAM_NAME);
        assertThat(ownerTeam.ownerAccountId()).isEqualTo(ownerTeam.ownerId());
        // 演示团队标记为模拟业务数据。
        assertThat(ownerTeam.simulatedBusinessData()).isTrue();

        // 所属项目：V5 补的项目到团队外键必须落在演示团队上。
        List<ProjectRow> projects = jdbcTemplate.query(
                "SELECT id, name, team_id FROM project WHERE team_id = ? ORDER BY id",
                (rs, rowNum) -> new ProjectRow(rs.getLong("id"), rs.getString("name"), rs.getLong("team_id")),
                ownerTeam.teamId());
        assertThat(projects).hasSize(2);
        assertThat(projects).extracting(ProjectRow::teamId).containsOnly(ownerTeam.teamId());
        assertThat(projects).extracting(ProjectRow::name)
                .containsExactlyInAnyOrder("选型比价演示项目", "预算结算演示项目");

        // 普通成员：一条有效成员关系。
        List<MembershipRow> memberships = jdbcTemplate.query("""
                        SELECT a.username, m.status
                        FROM team_membership m
                        JOIN account a ON a.id = m.account_id
                        WHERE m.team_id = ?
                        ORDER BY a.username
                        """,
                (rs, rowNum) -> new MembershipRow(rs.getString("username"), rs.getString("status")),
                ownerTeam.teamId());
        assertThat(memberships).containsExactly(new MembershipRow(DEMO_MEMBER_USERNAME, "ACTIVE"));

        // 已注册但未入队的账号：账号存在，且不属于任何团队。
        assertThat(countByUsername(DEMO_UNJOINED_USERNAME)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM team_membership m
                        JOIN account a ON a.id = m.account_id
                        WHERE a.username = ?
                        """, Long.class, DEMO_UNJOINED_USERNAME)).isZero();

        // 平台管理员：管理员标记为 TRUE，且不负责演示团队。
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_admin FROM account WHERE username = ?", Boolean.class, DEMO_ADMIN_USERNAME)).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM team t
                        JOIN account a ON a.id = t.owner_account_id
                        WHERE a.username = ?
                        """, Long.class, DEMO_ADMIN_USERNAME)).isZero();

        // 账号总量固定，种子不引入额外账号。
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM account", Long.class)).isEqualTo(4L);
    }

    @Test
    void seededOwnerLogsInAndPassesOwnTeamOwnerCheck() throws Exception {
        foundationSeedService.load(SeedFixtures.DEMO_PASSWORD);
        Long teamId = teamIdOfOwner(DEMO_OWNER_USERNAME);

        // 用真实登录取得的 Cookie 调用负责人验证入口。
        String ownerSession = login(DEMO_OWNER_USERNAME);
        HttpResponse<String> ownerCheck = ownerCheck(teamId, ownerSession);
        assertThat(ownerCheck.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(ownerCheck.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        assertThat(body.path("data").path("teamId").asLong()).isEqualTo(teamId);

        // 普通成员可以登录，但不因种子里的成员关系取得负责人权限。
        String memberSession = login(DEMO_MEMBER_USERNAME);
        assertThat(ownerCheck(teamId, memberSession).statusCode()).isEqualTo(403);
    }

    @Test
    void reloadingSeedReusesEverySeedRecord() {
        foundationSeedService.load(SeedFixtures.DEMO_PASSWORD);
        Map<String, Object> first = seedSnapshot();
        String ownerPasswordHash = jdbcTemplate.queryForObject(
                "SELECT password_hash FROM account WHERE username = ?", String.class, DEMO_OWNER_USERNAME);

        // 同一数据库重复加载。
        foundationSeedService.load(SeedFixtures.DEMO_PASSWORD);
        Map<String, Object> second = seedSnapshot();

        // 账号、团队、项目、成员关系的编号与内容全部不变。
        assertThat(second).isEqualTo(first);

        assertThat(SeedFixtures.count(jdbcTemplate, "account")).isEqualTo(4);
        assertThat(SeedFixtures.count(jdbcTemplate, "team")).isEqualTo(1);
        assertThat(SeedFixtures.count(jdbcTemplate, "project")).isEqualTo(2);
        assertThat(SeedFixtures.count(jdbcTemplate, "team_membership")).isEqualTo(1);

        // 同名账号的密码不被覆盖：重复加载不会重算哈希。
        assertThat(jdbcTemplate.queryForObject(
                "SELECT password_hash FROM account WHERE username = ?", String.class, DEMO_OWNER_USERNAME))
                .isEqualTo(ownerPasswordHash);
        // 团队名称没有唯一约束，去重靠种子入口自身的复用逻辑。
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM team WHERE name = ?", Long.class, DEMO_TEAM_NAME)).isEqualTo(1L);
    }

    /**
     * 关键记录快照：按编号排序，用于比较两次加载后的数据是否完全一致。
     */
    private Map<String, Object> seedSnapshot() {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("accounts", jdbcTemplate.query(
                "SELECT id, username, password_hash, is_admin FROM account ORDER BY id",
                (rs, rowNum) -> List.of(rs.getLong("id"), rs.getString("username"),
                        rs.getString("password_hash"), rs.getBoolean("is_admin"))));
        snapshot.put("teams", jdbcTemplate.query(
                "SELECT id, name, owner_account_id, simulated_business_data FROM team ORDER BY id",
                (rs, rowNum) -> List.of(rs.getLong("id"), rs.getString("name"),
                        rs.getLong("owner_account_id"), rs.getBoolean("simulated_business_data"))));
        snapshot.put("projects", jdbcTemplate.query(
                "SELECT id, name, team_id FROM project ORDER BY id",
                (rs, rowNum) -> List.of(rs.getLong("id"), rs.getString("name"),
                        String.valueOf(rs.getObject("team_id")))));
        snapshot.put("memberships", jdbcTemplate.query(
                "SELECT id, team_id, account_id, status FROM team_membership ORDER BY id",
                (rs, rowNum) -> List.of(rs.getLong("id"), rs.getLong("team_id"),
                        rs.getLong("account_id"), rs.getString("status"))));
        return snapshot;
    }

    private Long teamIdOfOwner(String ownerUsername) {
        return jdbcTemplate.queryForObject("""
                SELECT t.id FROM team t
                JOIN account a ON a.id = t.owner_account_id
                WHERE a.username = ?
                """, Long.class, ownerUsername);
    }

    private Long countByUsername(String username) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM account WHERE username = ?", Long.class, username);
    }

    private String login(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", SeedFixtures.DEMO_PASSWORD));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/login")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        String sessionId = extractSessionId(response);
        assertThat(sessionId).isNotBlank();
        // 响应不得回带密码或哈希。
        assertThat(response.body()).doesNotContain(SeedFixtures.DEMO_PASSWORD, "pbkdf2sha256");
        return sessionId;
    }

    private HttpResponse<String> ownerCheck(Long teamId, String sessionId) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(url("/api/v1/teams/" + teamId + "/owner-check")))
                .header("Cookie", "JSESSIONID=" + sessionId)
                .GET()
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String extractSessionId(HttpResponse<String> response) {
        List<String> cookies = new ArrayList<>(response.headers().allValues("set-cookie"));
        for (String cookie : cookies) {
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

    private record OwnerTeamRow(long ownerId, String ownerUsername, boolean ownerIsAdmin, String ownerPasswordHash,
                                long teamId, String teamName, long ownerAccountId, boolean simulatedBusinessData) {
    }

    private record ProjectRow(long id, String name, long teamId) {
    }

    private record MembershipRow(String username, String status) {
    }
}
