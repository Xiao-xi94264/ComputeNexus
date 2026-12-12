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
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 03 票验收：管理员登记第三方平台。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，身份一律来自真实登录：先用 foundation/06 的正式种子入口
 * {@link FoundationSeedService#load(String)} 写入演示账号，再经 {@code POST /api/v1/auth/login} 取得会话 Cookie。
 * 演示密码在运行时随机生成，仓库中不保存可复用的口令。
 *
 * <p>平台表由 V6 迁移建立，本票直接复用，不新增迁移。断言以库内记录为准：
 * 「不写库」核对 {@code platform} 行数为 0，成功登记与重复登记核对行数、来源链接和报价有效期。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlatformRegistrationTest {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "platform-registration-" + UUID.randomUUID();

    private static final String PLATFORMS_PATH = "/api/v1/admin/platforms";

    private static final String PLATFORM_A_URL = "https://platform-a.example/gpu-rental";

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
        cleanTables();
        foundationSeedService.load(DEMO_PASSWORD);
    }

    @AfterEach
    void cleanTables() {
        // 共享 H2 内存库在测试类之间保留数据：按外键方向先清明细表，再清平台与地基表。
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
    void unauthenticatedRequestIsRejectedWithoutWriting() throws Exception {
        // 完全没有会话 Cookie，请求体本身合法：仍先按未登录拒绝。
        assertAuthRequired(post(registrationBody("甲平台", PLATFORM_A_URL, 24), null));

        // 格式合法但容器内不存在的会话编号。
        assertAuthRequired(post(registrationBody("甲平台", PLATFORM_A_URL, 24),
                "00000000000000000000000000000000"));

        assertThat(platformCount()).isZero();
    }

    @Test
    void memberAndTeamOwnerAreRejectedWithoutWriting() throws Exception {
        String memberSession = login(FoundationSeedService.DEMO_MEMBER_USERNAME);

        // 普通成员：登录成功，但没有管理员身份。
        assertForbidden(post(registrationBody("甲平台", PLATFORM_A_URL, 24), memberSession));

        // 门禁先于入参校验：来源链接不合规也先按 403 拒绝，不改判为 422。
        assertForbidden(post(registrationBody("甲平台", "", 24), memberSession));

        // 仅有团队负责人身份：负责人权限只作用于所属团队，不授予平台维护权限。
        assertForbidden(post(registrationBody("甲平台", PLATFORM_A_URL, 24),
                login(FoundationSeedService.DEMO_OWNER_USERNAME)));

        assertThat(platformCount()).isZero();
    }

    @Test
    void adminRegistrationReturnsPlatformIdAndExplicitQuoteValidity() throws Exception {
        HttpResponse<String> response = post(registrationBody("甲平台", PLATFORM_A_URL, 48),
                login(FoundationSeedService.DEMO_ADMIN_USERNAME));

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");

        JsonNode data = body.path("data");
        long platformId = data.path("platformId").asLong();
        assertThat(platformId).isPositive();
        assertThat(data.path("name").asText()).isEqualTo("甲平台");
        assertThat(data.path("sourceUrl").asText()).isEqualTo(PLATFORM_A_URL);
        // 显式给出的报价有效期原样生效。
        assertThat(data.path("quoteValidityHours").asInt()).isEqualTo(48);

        // 登记结果落在 V6 的 platform 表：来源链接与有效期都能回查。
        assertThat(platformCount()).isEqualTo(1);
        Map<String, Object> stored = storedPlatform(platformId);
        assertThat(stored.get("name")).isEqualTo("甲平台");
        assertThat(stored.get("source_url")).isEqualTo(PLATFORM_A_URL);
        assertThat(stored.get("quote_validity_hours")).isEqualTo(48);
    }

    @Test
    void omittedQuoteValidityDefaultsToTwentyFourHours() throws Exception {
        HttpResponse<String> response = post(
                Map.of("name", "乙平台", "sourceUrl", "https://platform-b.example/gpu-rental"),
                login(FoundationSeedService.DEMO_ADMIN_USERNAME));

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode data = objectMapper.readTree(response.body()).path("data");
        // 未指定时默认 24 小时，且响应回显的是实际生效的值。
        assertThat(data.path("quoteValidityHours").asInt()).isEqualTo(24);

        long platformId = data.path("platformId").asLong();
        assertThat(storedPlatform(platformId).get("quote_validity_hours")).isEqualTo(24);
    }

    @Test
    void duplicateSourceUrlReturnsPlatformExistsAndKeepsOriginalOnly() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        HttpResponse<String> first = post(registrationBody("甲平台", PLATFORM_A_URL, 24), adminSession);
        assertThat(first.statusCode()).isEqualTo(201);
        long originalId = objectMapper.readTree(first.body()).path("data").path("platformId").asLong();

        // 相同来源链接、不同名称与有效期：按重复登记拒绝，不覆盖原记录。
        HttpResponse<String> duplicate = post(registrationBody("甲平台改名", PLATFORM_A_URL, 72), adminSession);

        assertThat(duplicate.statusCode()).isEqualTo(409);
        JsonNode body = objectMapper.readTree(duplicate.body());
        assertThat(body.path("code").asText()).isEqualTo("PLATFORM_EXISTS");
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();

        // 数据库中只有原记录，名称与有效期保持首次登记的值。
        assertThat(platformCount()).isEqualTo(1);
        Map<String, Object> stored = storedPlatform(originalId);
        assertThat(stored.get("name")).isEqualTo("甲平台");
        assertThat(stored.get("quote_validity_hours")).isEqualTo(24);
    }

    @Test
    void nonCompliantSourceIsRejectedWithoutWriting() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);

        // 来源链接必须是可核对的 http/https 公开页面地址。
        List<Object> invalidSources = List.of(
                "",                                  // 空白
                "not-a-url",                         // 不是绝对地址
                "/offers/a100x8",                    // 相对地址
                "ftp://platform-a.example/offers",   // 非 http/https 协议
                "javascript:alert(1)",               // 非网页协议
                "https://",                          // 缺少主机
                "https://platform-a.example/gpu-rental/" + "x".repeat(1024)); // 超出列长度

        for (Object invalidSource : invalidSources) {
            HttpResponse<String> response = post(
                    registrationBody("甲平台", invalidSource, 24), adminSession);
            assertInvalidSource(response, String.valueOf(invalidSource));
        }

        // 来源链接缺失同样按不合规来源拒绝。
        assertInvalidSource(post(Map.of("name", "甲平台"), adminSession), "missing");

        assertThat(platformCount()).isZero();
    }

    @Test
    void missingNameOrNonPositiveValidityIsRejectedWithoutWriting() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);

        // 名称是登记的必填内容。
        assertInvalidInput(post(Map.of("sourceUrl", PLATFORM_A_URL), adminSession));
        assertInvalidInput(post(Map.of("name", "   ", "sourceUrl", PLATFORM_A_URL), adminSession));

        // 报价有效期必须是正整数小时。
        assertInvalidInput(post(registrationBody("甲平台", PLATFORM_A_URL, 0), adminSession));
        assertInvalidInput(post(registrationBody("甲平台", PLATFORM_A_URL, -1), adminSession));

        assertThat(platformCount()).isZero();
    }

    private Map<String, Object> registrationBody(String name, Object sourceUrl, Integer quoteValidityHours) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        if (sourceUrl != null) {
            body.put("sourceUrl", sourceUrl);
        }
        if (quoteValidityHours != null) {
            body.put("quoteValidityHours", quoteValidityHours);
        }
        return body;
    }

    private long platformCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM platform", Long.class);
        return count == null ? 0L : count;
    }

    private Map<String, Object> storedPlatform(long platformId) {
        return jdbcTemplate.queryForMap(
                "SELECT name, source_url, quote_validity_hours FROM platform WHERE id = ?", platformId);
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

    private void assertInvalidSource(HttpResponse<String> response, String source) throws Exception {
        assertThat(response.statusCode()).as("来源链接：%s", source).isEqualTo(422);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).as("来源链接：%s", source).isEqualTo("INVALID_SOURCE");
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

    private HttpResponse<String> post(Object body, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(PLATFORMS_PATH)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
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
