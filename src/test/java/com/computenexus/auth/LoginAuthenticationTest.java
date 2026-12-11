package com.computenexus.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.catalina.Context;
import org.apache.catalina.Manager;
import org.apache.catalina.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.embedded.tomcat.TomcatWebServer;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 登录与会话身份集成验收测试，对应 03 票：登录并识别已注册账号。
 * 使用 RANDOM_PORT 启动真实内嵌容器，经真实 HTTP 与 Set-Cookie 完成登录，
 * 数据库使用真实 H2 + Flyway 迁移，账号一律通过注册接口创建。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LoginAuthenticationTest {

    private static final String LOGIN_PATH = "/api/v1/auth/login";

    private static final String ME_PATH = "/api/v1/auth/me";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ServletWebServerApplicationContext serverContext;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeEach
    void cleanAccountTable() {
        // 共享 H2 内存库在测试类之间保留数据，每个用例前清空账号表保证隔离。
        jdbcTemplate.update("DELETE FROM account");
    }

    @Test
    void loginWithRegisteredAccountEstablishesSessionAndMeReturnsSameAccount() throws Exception {
        // 注册时用户名与密码都带首尾空格，按 02 的规则会被去除。
        Long registeredId = register("  Alice  ", "  S3cret!Pass  ");
        assertThat(registeredId).isNotNull();

        // 登录使用大小写变体，密码去掉首尾空格，验证与注册一致的修剪处理。
        HttpResponse<String> loginResponse = postLogin("  aLiCe  ", "S3cret!Pass", null);
        assertThat(loginResponse.statusCode()).isEqualTo(200);

        JsonNode loginBody = objectMapper.readTree(loginResponse.body());
        assertThat(loginBody.path("code").asText()).isEqualTo("0");
        assertThat(loginBody.path("data").path("id").asLong()).isEqualTo(registeredId);
        assertThat(loginBody.path("data").path("username").asText()).isEqualTo("Alice");

        String sessionId = extractSessionId(loginResponse);
        assertThat(sessionId).isNotBlank();
        assertThat(loginResponse.headers().allValues("set-cookie"))
                .anyMatch(cookie -> cookie.contains("JSESSIONID=") && cookie.toLowerCase().contains("httponly"));

        // 携带登录响应实际下发的会话 Cookie 访问受保护入口。
        HttpResponse<String> meResponse = getMe(sessionId);
        assertThat(meResponse.statusCode()).isEqualTo(200);

        JsonNode meBody = objectMapper.readTree(meResponse.body());
        assertThat(meBody.path("code").asText()).isEqualTo("0");
        assertThat(meBody.path("data").path("id").asLong()).isEqualTo(registeredId);
        assertThat(meBody.path("data").path("username").asText()).isEqualTo("Alice");
        // 受保护入口只返回账号公开字段。
        assertThat(meBody.path("data").size()).isEqualTo(2);
        assertThat(meBody.path("data").has("password")).isFalse();
        assertThat(meBody.path("data").has("passwordHash")).isFalse();

        // 响应不得泄露密码、哈希或会话凭据。
        assertThat(meResponse.body()).doesNotContain("S3cret!Pass", "pbkdf2sha256", sessionId);
    }

    @Test
    void wrongPasswordAndUnknownUsernameReturnSameUnauthorizedWithoutSession() throws Exception {
        register("Alice", "S3cret!Pass");

        HttpResponse<String> wrongPassword = postLogin("Alice", "wrong-password", null);
        HttpResponse<String> unknownUsername = postLogin("ghost", "S3cret!Pass", null);

        assertThat(wrongPassword.statusCode()).isEqualTo(401);
        assertThat(unknownUsername.statusCode()).isEqualTo(401);
        assertThat(extractSessionId(wrongPassword)).isNull();
        assertThat(extractSessionId(unknownUsername)).isNull();

        JsonNode wrongBody = objectMapper.readTree(wrongPassword.body());
        JsonNode unknownBody = objectMapper.readTree(unknownUsername.body());
        assertThat(wrongBody.path("code").asText()).isEqualTo("401");
        assertThat(unknownBody.path("code").asText()).isEqualTo("401");
        // 两种失败必须给出完全相同的提示，避免暴露账号是否存在。
        assertThat(wrongBody.path("message").asText())
                .isEqualTo(unknownBody.path("message").asText());
        assertThat(wrongBody.path("data").isNull()).isTrue();

        // 登录失败不得建立登录态。
        assertThat(getMe(null).statusCode()).isEqualTo(401);
        assertThat(wrongPassword.body()).doesNotContain("S3cret!Pass", "pbkdf2sha256");

        // 缺失登录请求体同样返回统一的 401 返回体。
        HttpResponse<String> missingBody = postLoginWithoutBody();
        assertThat(missingBody.statusCode()).isEqualTo(401);
        assertThat(objectMapper.readTree(missingBody.body()).path("code").asText()).isEqualTo("401");
    }

    @Test
    void missingInvalidOrExpiredSessionIsRejectedByMe() throws Exception {
        register("Alice", "S3cret!Pass");

        // 无 Cookie。
        assertThat(getMe(null).statusCode()).isEqualTo(401);

        // 无效 Cookie：格式合法但容器中不存在该会话。
        HttpResponse<String> invalid = getMe("00000000000000000000000000000000");
        assertThat(invalid.statusCode()).isEqualTo(401);
        assertThat(objectMapper.readTree(invalid.body()).path("code").asText()).isEqualTo("401");

        // 失效会话：先正常登录，再由容器使会话过期。
        HttpResponse<String> loginResponse = postLogin("Alice", "S3cret!Pass", null);
        String sessionId = extractSessionId(loginResponse);
        assertThat(getMe(sessionId).statusCode()).isEqualTo(200);

        expireSession(sessionId);

        HttpResponse<String> expired = getMe(sessionId);
        assertThat(expired.statusCode()).isEqualTo(401);
        assertThat(objectMapper.readTree(expired.body()).path("code").asText()).isEqualTo("401");
    }

    @Test
    void successfulLoginRotatesExistingSessionId() throws Exception {
        register("Alice", "S3cret!Pass");

        HttpResponse<String> firstLogin = postLogin("Alice", "S3cret!Pass", null);
        String firstSessionId = extractSessionId(firstLogin);
        assertThat(firstSessionId).isNotBlank();
        assertThat(getMe(firstSessionId).statusCode()).isEqualTo(200);

        // 已有会话时再次成功登录，必须更换会话 ID，旧凭据随之失效。
        HttpResponse<String> secondLogin = postLogin("Alice", "S3cret!Pass", firstSessionId);
        String secondSessionId = extractSessionId(secondLogin);
        assertThat(secondSessionId).isNotBlank();
        assertThat(secondSessionId).isNotEqualTo(firstSessionId);

        assertThat(getMe(firstSessionId).statusCode()).isEqualTo(401);

        HttpResponse<String> meWithNewSession = getMe(secondSessionId);
        assertThat(meWithNewSession.statusCode()).isEqualTo(200);
        JsonNode meBody = objectMapper.readTree(meWithNewSession.body());
        assertThat(meBody.path("data").path("username").asText()).isEqualTo("Alice");
    }

    private Long register(String username, String password) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", password));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/register")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("id").asLong();
    }

    private HttpResponse<String> postLogin(String username, String password, String sessionId) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", password));
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(LOGIN_PATH)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getMe(String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(ME_PATH))).GET();
        if (sessionId != null) {
            builder.header("Cookie", "JSESSIONID=" + sessionId);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postLoginWithoutBody() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url(LOGIN_PATH)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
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
