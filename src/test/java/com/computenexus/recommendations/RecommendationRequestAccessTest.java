package com.computenexus.recommendations;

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
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 01 票验收：选型需求本人查询的访问范围。
 *
 * <p>身份一律来自真实登录：先用 foundation/06 的正式种子入口
 * {@link FoundationSeedService#load(String)} 写入演示账号，再用实际登录取得的会话 Cookie 请求接口。
 * 演示密码在运行时随机生成，仓库中不保存可复用的口令。
 *
 * <p>本票只有读取入口，创建需求留给后续票，因此库内的选型需求由测试夹具直接写入
 * {@code recommendation_request}，再通过 HTTP 读取，验证「已保存的条件和状态」确实来自持久化记录。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RecommendationRequestAccessTest {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "recommendation-access-" + UUID.randomUUID();

    private static final String REQUESTS_PATH = "/api/v1/recommendation-requests/";

    private static final String CONTENT = "两张 4090 训练一周";

    /** 必须满足的条件：本票只保存并原样返回，条件语义留给 02、06 票。 */
    private static final String MUST_SATISFY_CONDITIONS = """
            {"gpuCount":2,"minGpuMemoryGb":24,"maxTotalCost":1000.00}""";

    /** 排序偏好：本票只保存并原样返回，偏好语义留给 03 票。 */
    private static final String SORT_PREFERENCES = """
            [{"type":"GPU_MODEL","value":"RTX 4090"},{"type":"LOWEST_TOTAL_COST"}]""";

    private static final LocalDateTime RECORDED_AT = LocalDateTime.of(2026, 12, 11, 9, 30);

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
        foundationSeedService.load(DEMO_PASSWORD);
    }

    @AfterEach
    void cleanSeedTables() {
        jdbcTemplate.update("DELETE FROM recommendation_clarification");
        jdbcTemplate.update("DELETE FROM recommendation_request");
        jdbcTemplate.update("DELETE FROM project");
        jdbcTemplate.update("DELETE FROM team_membership");
        jdbcTemplate.update("DELETE FROM team");
        jdbcTemplate.update("DELETE FROM account");
    }

    @Test
    void ownerReadsOwnRequestWithSavedConditionsAndStatus() throws Exception {
        long requestId = insertRequest(accountId(FoundationSeedService.DEMO_MEMBER_USERNAME), "PENDING_INPUT");

        HttpResponse<String> response = get(REQUESTS_PATH + requestId, login(FoundationSeedService.DEMO_MEMBER_USERNAME));
        assertThat(response.statusCode()).isEqualTo(200);

        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");

        JsonNode data = body.path("data");
        assertThat(data.path("requestId").asLong()).isEqualTo(requestId);
        assertThat(data.path("content").asText()).isEqualTo(CONTENT);
        assertThat(data.path("status").asText()).isEqualTo("PENDING_INPUT");
        // 已保存的条件按写入时的结构原样返回。
        assertThat(data.path("mustSatisfyConditions")).isEqualTo(objectMapper.readTree(MUST_SATISFY_CONDITIONS));
        assertThat(data.path("sortPreferences")).isEqualTo(objectMapper.readTree(SORT_PREFERENCES));
        assertThat(data.path("rentalDurationHours").decimalValue()).isEqualByComparingTo("168.00");
        assertThat(data.path("budgetAmount").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(data.path("currency").asText()).isEqualTo("CNY");
        assertThat(Instant.parse(data.path("recordedAt").asText())).isEqualTo(savedRecordedAt(requestId));

        // 读取不改变记录：状态与记录时间保持写入值。
        assertThat(savedStatus(requestId)).isEqualTo("PENDING_INPUT");
        assertThat(savedRecordedAt(requestId))
                .isEqualTo(RECORDED_AT.atZone(ZoneId.systemDefault()).toInstant());
    }

    @Test
    void missingOrInvalidSessionReturnsAuthRequired() throws Exception {
        long requestId = insertRequest(accountId(FoundationSeedService.DEMO_MEMBER_USERNAME), "MATCHED");

        // 完全没有会话 Cookie：即使编号存在，也先按未登录拒绝。
        assertAuthRequired(get(REQUESTS_PATH + requestId, null));

        // 格式合法但容器内不存在的会话编号。
        assertAuthRequired(get(REQUESTS_PATH + requestId, "00000000000000000000000000000000"));
    }

    @Test
    void otherAccountAndUnknownRequestAreIndistinguishable() throws Exception {
        long requestId = insertRequest(accountId(FoundationSeedService.DEMO_MEMBER_USERNAME), "NO_MATCH");

        // 其他账号读取同一编号：按不可见处理。
        HttpResponse<String> otherAccount = get(REQUESTS_PATH + requestId,
                login(FoundationSeedService.DEMO_OWNER_USERNAME));
        assertDemandNotFound(otherAccount);

        // 不存在的编号：与上一响应完全一致，不泄露编号是否存在。
        HttpResponse<String> unknown = get(REQUESTS_PATH + 9_999_999L,
                login(FoundationSeedService.DEMO_MEMBER_USERNAME));
        assertDemandNotFound(unknown);
        assertThat(objectMapper.readTree(unknown.body())).isEqualTo(objectMapper.readTree(otherAccount.body()));

        // 管理员身份不扩大本人查询范围：不是自己的需求同样不可见。
        assertDemandNotFound(get(REQUESTS_PATH + requestId, login(FoundationSeedService.DEMO_ADMIN_USERNAME)));

        // 非数字编号同样按不可见处理，而不是暴露查询细节。
        assertDemandNotFound(get(REQUESTS_PATH + "abc", login(FoundationSeedService.DEMO_MEMBER_USERNAME)));
    }

    @Test
    void everySavedStatusIsReturnedAsStored() throws Exception {
        long memberAccountId = accountId(FoundationSeedService.DEMO_MEMBER_USERNAME);
        String memberSession = login(FoundationSeedService.DEMO_MEMBER_USERNAME);

        // 三种状态都按库内保存值返回，读取路径不做任何流转。
        for (String status : List.of("PENDING_INPUT", "MATCHED", "NO_MATCH")) {
            long requestId = insertRequest(memberAccountId, status);
            JsonNode data = objectMapper.readTree(get(REQUESTS_PATH + requestId, memberSession).body()).path("data");
            assertThat(data.path("status").asText()).as("状态 %s 应原样返回", status).isEqualTo(status);
        }
    }

    @Test
    void budgetAndCurrencyAreSavedTogether() {
        long memberAccountId = accountId(FoundationSeedService.DEMO_MEMBER_USERNAME);

        // 只有预算没有币种，或只有币种没有预算，都不是可用的选型条件。
        assertThatThrownBy(() -> insertRequest(memberAccountId, "PENDING_INPUT", new BigDecimal("1000.00"), null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertRequest(memberAccountId, "PENDING_INPUT", null, "CNY"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private long insertRequest(long accountId, String status) {
        return insertRequest(accountId, status, new BigDecimal("1000.00"), "CNY");
    }

    private long insertRequest(long accountId, String status, BigDecimal budgetAmount, String currency) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO recommendation_request
                        (account_id, content, must_satisfy_conditions, sort_preferences, status,
                         rental_duration_hours, budget_amount, currency, recorded_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, accountId);
            statement.setString(2, CONTENT);
            statement.setString(3, MUST_SATISFY_CONDITIONS);
            statement.setString(4, SORT_PREFERENCES);
            statement.setString(5, status);
            statement.setBigDecimal(6, new BigDecimal("168.00"));
            statement.setBigDecimal(7, budgetAmount);
            statement.setString(8, currency);
            statement.setTimestamp(9, java.sql.Timestamp.valueOf(RECORDED_AT));
            return statement;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    private long accountId(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM account WHERE username = ?", Long.class, username);
    }

    private String savedStatus(long requestId) {
        return jdbcTemplate.queryForObject("SELECT status FROM recommendation_request WHERE id = ?",
                String.class, requestId);
    }

    private Instant savedRecordedAt(long requestId) {
        java.sql.Timestamp recordedAt = jdbcTemplate.queryForObject(
                "SELECT recorded_at FROM recommendation_request WHERE id = ?", java.sql.Timestamp.class, requestId);
        return recordedAt.toInstant();
    }

    private void assertAuthRequired(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(401);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("AUTH_REQUIRED");
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private void assertDemandNotFound(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(404);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("DEMAND_NOT_FOUND");
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path))).GET();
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

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
