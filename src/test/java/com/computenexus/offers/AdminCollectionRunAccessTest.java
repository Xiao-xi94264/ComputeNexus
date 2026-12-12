package com.computenexus.offers;

import com.computenexus.service.FoundationSeedService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 02 票验收：采集记录管理员接口的访问门禁。
 *
 * <p>身份一律来自真实登录：先用 foundation/06 的正式种子入口
 * {@link FoundationSeedService#load(String)} 写入演示账号，再用实际登录取得的会话 Cookie 请求接口。
 * 演示密码在运行时随机生成，仓库中不保存可复用的口令。
 *
 * <p>本入口的错误码与地基通用码刻意不同：401 的 {@code Result.code} 为 {@code AUTH_REQUIRED}，
 * 403 的为 {@code FORBIDDEN}。既有入口不受影响，由单独用例核对 {@code /auth/me} 与
 * {@code /owner-check} 仍返回数字码 {@code 401}／{@code 403}，公开方案查询对匿名用户仍然开放。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminCollectionRunAccessTest {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "admin-access-" + UUID.randomUUID();

    private static final String ADMIN_RUNS_PATH = "/api/v1/admin/collection-runs";

    @LocalServerPort
    private int port;

    @Autowired
    private FoundationSeedService foundationSeedService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeEach
    void loadDemoSeed() {
        cleanSeedTables();
        // 正式种子入口：只写真实账号、团队、成员关系与项目，不写采集记录。
        foundationSeedService.load(DEMO_PASSWORD);
    }

    @AfterEach
    void cleanSeedTables() {
        // 11 票起采集记录表落地并有真实读取：与报价目录一起清理，空页断言不再依赖表不存在。
        jdbcTemplate.update("DELETE FROM collection_run");
        jdbcTemplate.update("DELETE FROM reference_quote");
        jdbcTemplate.update("DELETE FROM offer");
        jdbcTemplate.update("DELETE FROM gpu_model");
        jdbcTemplate.update("DELETE FROM platform");
        jdbcTemplate.update("DELETE FROM project");
        jdbcTemplate.update("DELETE FROM team_membership");
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
    }

    @Test
    void missingOrInvalidSessionReturnsAuthRequired() throws Exception {
        // 完全没有会话 Cookie。
        assertAuthRequired(get(ADMIN_RUNS_PATH, null));

        // 格式合法但容器内不存在的会话编号。
        assertAuthRequired(get(ADMIN_RUNS_PATH, "00000000000000000000000000000000"));
    }

    @Test
    void sessionPointingToDeletedAccountReturnsAuthRequired() throws Exception {
        // 会话仍然存在，但会话指向的账号已被删除：按会话无效处理。
        String sessionId = login(FoundationSeedService.DEMO_UNJOINED_USERNAME);
        jdbcTemplate.update("DELETE FROM account WHERE username = ?",
                FoundationSeedService.DEMO_UNJOINED_USERNAME);

        assertAuthRequired(get(ADMIN_RUNS_PATH, sessionId));
    }

    @Test
    void memberAndTeamOwnerAreForbidden() throws Exception {
        // 普通成员：登录成功，但没有管理员身份。
        assertForbidden(get(ADMIN_RUNS_PATH, login(FoundationSeedService.DEMO_MEMBER_USERNAME)));

        // 仅有团队负责人身份：负责人权限只作用于所属团队，不授予管理员权限。
        assertForbidden(get(ADMIN_RUNS_PATH, login(FoundationSeedService.DEMO_OWNER_USERNAME)));
    }

    @Test
    void adminReadsEmptyCollectionRunPage() throws Exception {
        HttpResponse<String> response = get(ADMIN_RUNS_PATH, login(FoundationSeedService.DEMO_ADMIN_USERNAME));
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");

        JsonNode data = body.path("data");
        // 复用 2-1 的分页约定：页码从 1 开始，默认 20 条。
        assertThat(data.path("page").asInt()).isEqualTo(1);
        assertThat(data.path("pageSize").asInt()).isEqualTo(20);
        // 表内没有记录时仍返回统一结构的空页，而不是 404 或 500（真实读取由 11 票接通）。
        assertThat(data.path("items").isArray()).isTrue();
        assertThat(data.path("items")).isEmpty();
        assertThat(data.path("totalItems").asLong()).isZero();
        assertThat(data.path("totalPages").asInt()).isZero();
    }

    @Test
    void adminPageBoundsAreEchoedAndPlatformFilterAccepted() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);

        // 分页参数被接受并原样回显；超出总页数仍是 200 空页。
        JsonNode paged = dataOf(get(ADMIN_RUNS_PATH + "?page=2&pageSize=5", adminSession));
        assertThat(paged.path("page").asInt()).isEqualTo(2);
        assertThat(paged.path("pageSize").asInt()).isEqualTo(5);
        assertThat(paged.path("items")).isEmpty();
        assertThat(paged.path("totalPages").asInt()).isZero();

        // 第三方平台筛选属于本接口入参；采集记录表落地前仍返回统一结构的空页。
        String platform = URLEncoder.encode("甲平台", StandardCharsets.UTF_8);
        JsonNode filtered = dataOf(get(ADMIN_RUNS_PATH + "?platform=" + platform, adminSession));
        assertThat(filtered.path("items")).isEmpty();
    }

    @Test
    void invalidPagingIsRejectedForAdmin() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);

        // 管理员身份不放宽入参校验：越界与非数字分页都返回 400 / INVALID_INPUT。
        assertInvalidInput(get(ADMIN_RUNS_PATH + "?page=0", adminSession));
        assertInvalidInput(get(ADMIN_RUNS_PATH + "?page=-1", adminSession));
        assertInvalidInput(get(ADMIN_RUNS_PATH + "?pageSize=0", adminSession));
        assertInvalidInput(get(ADMIN_RUNS_PATH + "?pageSize=101", adminSession));
        assertInvalidInput(get(ADMIN_RUNS_PATH + "?page=abc", adminSession));
        assertInvalidInput(get(ADMIN_RUNS_PATH + "?pageSize=abc", adminSession));
    }

    @Test
    void gateRunsBeforeQuery() throws Exception {
        // 未登录时即使分页非法，也先按 401 拒绝：身份失败不会走到入参校验与查询。
        assertAuthRequired(get(ADMIN_RUNS_PATH + "?page=0", null));

        // 登录但没有管理员权限时同样先按 403 拒绝，不因入参非法改判 400。
        assertForbidden(get(ADMIN_RUNS_PATH + "?page=0", login(FoundationSeedService.DEMO_MEMBER_USERNAME)));
    }

    @Test
    void publicOffersStayAnonymous() throws Exception {
        HttpResponse<String> response = get("/api/v1/offers", null);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("0");
    }

    @Test
    void existingEntriesKeepNumericErrorCodes() throws Exception {
        // /auth/me 未登录仍是数字码 401。
        HttpResponse<String> meWithoutSession = get("/api/v1/auth/me", null);
        assertThat(meWithoutSession.statusCode()).isEqualTo(401);
        assertThat(objectMapper.readTree(meWithoutSession.body()).path("code").asText()).isEqualTo("401");

        // /auth/me 登录后返回当前账号。
        String memberSession = login(FoundationSeedService.DEMO_MEMBER_USERNAME);
        HttpResponse<String> me = get("/api/v1/auth/me", memberSession);
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(me.body()).path("data").path("username").asText())
                .isEqualTo(FoundationSeedService.DEMO_MEMBER_USERNAME);

        // /owner-check 非负责人仍是数字码 403，负责人仍是 200。
        Long teamId = demoTeamId();
        HttpResponse<String> ownerCheckRejected = get("/api/v1/teams/" + teamId + "/owner-check", memberSession);
        assertThat(ownerCheckRejected.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(ownerCheckRejected.body()).path("code").asText()).isEqualTo("403");

        HttpResponse<String> ownerCheckAllowed = get("/api/v1/teams/" + teamId + "/owner-check",
                login(FoundationSeedService.DEMO_OWNER_USERNAME));
        assertThat(ownerCheckAllowed.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(ownerCheckAllowed.body()).path("code").asText()).isEqualTo("0");
    }

    private Long demoTeamId() {
        return jdbcTemplate.queryForObject("SELECT id FROM team WHERE name = ?", Long.class,
                FoundationSeedService.DEMO_TEAM_NAME);
    }

    private void assertAuthRequired(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(401);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("AUTH_REQUIRED");
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private void assertForbidden(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(403);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("FORBIDDEN");
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private void assertInvalidInput(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("INVALID_INPUT");
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private JsonNode dataOf(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        return body.path("data");
    }

    private HttpResponse<String> get(String pathAndQuery, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(pathAndQuery))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String login(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", DEMO_PASSWORD));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/login")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("种子账号应能实际登录").isEqualTo(200);
        String sessionId = extractSessionId(response);
        assertThat(sessionId).isNotBlank();
        return sessionId;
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

    private String url(String pathAndQuery) {
        return "http://localhost:" + port + pathAndQuery;
    }
}
