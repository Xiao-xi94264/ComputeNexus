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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 04 票验收：管理员维护 GPU 型号与厂商官方来源。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，身份来自真实登录：先经 foundation/06 的正式种子入口
 * {@link FoundationSeedService#load(String)} 写入演示账号，再用登录取得的会话 Cookie 请求接口。
 * 演示密码运行时随机生成，仓库中不保存可复用口令。
 *
 * <p>来源判定按本票确认的口径：只做结构校验（绝对 http/https URL、必须有主机名、
 * 无空白与用户信息、长度不超过迁移列宽 1024），不引入厂商域名白名单。
 * 数据库中保留的型号、参数与来源一律以接口返回后的回查结果为准。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GpuModelMaintenanceTest {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "gpu-model-maintenance-" + UUID.randomUUID();

    private static final String GPU_MODELS_PATH = "/api/v1/admin/gpu-models";

    private static final String VALID_SOURCE = "https://www.nvidia.com/zh-cn/data-center/h100/";

    private static final String H100_PARAMETERS = "显存 80GB HBM3；FP16 989 TFLOPS；功耗 700W";

    private static final String H200_PARAMETERS = "显存 141GB HBM3e；FP16 989 TFLOPS；功耗 700W";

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
        // 共享 H2 内存库在测试类之间保留数据：按外键方向先清明细表。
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
    void adminCreatesGpuModelAndDatabaseKeepsNameParametersAndSource() throws Exception {
        HttpResponse<String> response = post(GPU_MODELS_PATH,
                payload("NVIDIA H100", H100_PARAMETERS, VALID_SOURCE),
                login(FoundationSeedService.DEMO_ADMIN_USERNAME));

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");

        JsonNode data = body.path("data");
        long gpuModelId = data.path("gpuModelId").asLong();
        assertThat(gpuModelId).isPositive();
        assertThat(data.path("name").asText()).isEqualTo("NVIDIA H100");
        assertThat(data.path("parameters").asText()).isEqualTo(H100_PARAMETERS);
        assertThat(data.path("sourceUrl").asText()).isEqualTo(VALID_SOURCE);

        // 数据库回查：型号、参数与厂商官方来源与本次请求一致。
        Map<String, Object> row = gpuModelRow(gpuModelId);
        assertThat(row.get("NAME")).isEqualTo("NVIDIA H100");
        assertThat(row.get("PARAMETERS")).isEqualTo(H100_PARAMETERS);
        assertThat(row.get("SOURCE_URL")).isEqualTo(VALID_SOURCE);
        assertThat(gpuModelCount()).isEqualTo(1);
    }

    @Test
    void plainHttpSourceIsAccepted() throws Exception {
        // 结构校验口径允许 http：来源可核验性由管理员负责，不按 scheme 之外的条件收紧。
        String httpSource = "http://www.nvidia.com/zh-cn/data-center/h100/";
        HttpResponse<String> response = post(GPU_MODELS_PATH,
                payload("NVIDIA H100", H100_PARAMETERS, httpSource),
                login(FoundationSeedService.DEMO_ADMIN_USERNAME));

        assertThat(response.statusCode()).isEqualTo(201);
        long gpuModelId = objectMapper.readTree(response.body()).path("data").path("gpuModelId").asLong();
        assertThat(gpuModelRow(gpuModelId).get("SOURCE_URL")).isEqualTo(httpSource);
    }

    @Test
    void adminUpdatesGpuModelInPlace() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, VALID_SOURCE);

        String updatedSource = "https://www.nvidia.com/zh-cn/data-center/h200/";
        HttpResponse<String> response = put(GPU_MODELS_PATH + "/" + gpuModelId,
                payload("NVIDIA H200", H200_PARAMETERS, updatedSource), adminSession);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");

        JsonNode data = body.path("data");
        assertThat(data.path("gpuModelId").asLong()).isEqualTo(gpuModelId);
        assertThat(data.path("name").asText()).isEqualTo("NVIDIA H200");
        assertThat(data.path("parameters").asText()).isEqualTo(H200_PARAMETERS);
        assertThat(data.path("sourceUrl").asText()).isEqualTo(updatedSource);

        // 更新是原位覆盖：编号与记录数量不变，旧来源不再存在。
        Map<String, Object> row = gpuModelRow(gpuModelId);
        assertThat(row.get("NAME")).isEqualTo("NVIDIA H200");
        assertThat(row.get("PARAMETERS")).isEqualTo(H200_PARAMETERS);
        assertThat(row.get("SOURCE_URL")).isEqualTo(updatedSource);
        assertThat(gpuModelCount()).isEqualTo(1);
    }

    @Test
    void invalidSourceOnCreateIsRejectedWithoutWriting() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);

        for (String invalidSource : invalidSources()) {
            HttpResponse<String> response = post(GPU_MODELS_PATH,
                    payload("NVIDIA H100", H100_PARAMETERS, invalidSource), adminSession);

            assertError(response, 422, "INVALID_SOURCE");
        }

        // 缺少来源链接同样按来源不合规拒绝：GPU 参数必须可回溯到厂商官方来源。
        Map<String, Object> missingSource = payload("NVIDIA H100", H100_PARAMETERS, null);
        missingSource.remove("sourceUrl");
        assertError(post(GPU_MODELS_PATH, missingSource, adminSession), 422, "INVALID_SOURCE");

        assertThat(gpuModelCount()).isZero();
    }

    @Test
    void invalidSourceOnUpdateKeepsOriginalRecord() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, VALID_SOURCE);

        for (String invalidSource : invalidSources()) {
            HttpResponse<String> response = put(GPU_MODELS_PATH + "/" + gpuModelId,
                    payload("被覆盖的名称", "被覆盖的参数", invalidSource), adminSession);

            assertError(response, 422, "INVALID_SOURCE");

            // 每次拒绝后原记录保持原值，且没有新增记录。
            Map<String, Object> row = gpuModelRow(gpuModelId);
            assertThat(row.get("NAME")).isEqualTo("NVIDIA H100");
            assertThat(row.get("PARAMETERS")).isEqualTo(H100_PARAMETERS);
            assertThat(row.get("SOURCE_URL")).isEqualTo(VALID_SOURCE);
            assertThat(gpuModelCount()).isEqualTo(1);
        }
    }

    @Test
    void duplicateSourceUrlOnCreateIsRejected() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long existingId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, VALID_SOURCE);

        HttpResponse<String> response = post(GPU_MODELS_PATH,
                payload("另一个型号名称", H200_PARAMETERS, VALID_SOURCE), adminSession);

        assertError(response, 409, "DUPLICATE_RECORD");
        assertThat(gpuModelCount()).isEqualTo(1);
        assertThat(gpuModelRow(existingId).get("NAME")).isEqualTo("NVIDIA H100");
    }

    @Test
    void duplicateSourceUrlOnUpdateIsRejectedAndOtherRecordKept() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, VALID_SOURCE);
        String otherSource = "https://www.nvidia.com/zh-cn/data-center/h200/";
        long otherId = createGpuModel(adminSession, "NVIDIA H200", H200_PARAMETERS, otherSource);

        // 把 H200 的来源改成已被 H100 占用的链接：拒绝且不改写任一条记录。
        HttpResponse<String> response = put(GPU_MODELS_PATH + "/" + otherId,
                payload("NVIDIA H200", H200_PARAMETERS, VALID_SOURCE), adminSession);

        assertError(response, 409, "DUPLICATE_RECORD");
        assertThat(gpuModelCount()).isEqualTo(2);
        Map<String, Object> otherRow = gpuModelRow(otherId);
        assertThat(otherRow.get("NAME")).isEqualTo("NVIDIA H200");
        assertThat(otherRow.get("SOURCE_URL")).isEqualTo(otherSource);
    }

    @Test
    void unknownGpuModelReturnsNotFound() throws Exception {
        HttpResponse<String> response = put(GPU_MODELS_PATH + "/999999",
                payload("NVIDIA H100", H100_PARAMETERS, VALID_SOURCE),
                login(FoundationSeedService.DEMO_ADMIN_USERNAME));

        assertError(response, 404, "GPU_MODEL_NOT_FOUND");
        assertThat(gpuModelCount()).isZero();
    }

    @Test
    void anonymousAndNonAdminCannotWrite() throws Exception {
        // 未登录：401 AUTH_REQUIRED，不写入。
        assertError(post(GPU_MODELS_PATH, payload("NVIDIA H100", H100_PARAMETERS, VALID_SOURCE), null),
                401, "AUTH_REQUIRED");

        // 普通成员与仅有团队负责人身份：403 FORBIDDEN，不写入。
        assertError(post(GPU_MODELS_PATH, payload("NVIDIA H100", H100_PARAMETERS, VALID_SOURCE),
                login(FoundationSeedService.DEMO_MEMBER_USERNAME)), 403, "FORBIDDEN");
        assertError(post(GPU_MODELS_PATH, payload("NVIDIA H100", H100_PARAMETERS, VALID_SOURCE),
                login(FoundationSeedService.DEMO_OWNER_USERNAME)), 403, "FORBIDDEN");

        // 更新入口同样只对管理员开放。
        assertError(put(GPU_MODELS_PATH + "/1", payload("NVIDIA H100", H100_PARAMETERS, VALID_SOURCE), null),
                401, "AUTH_REQUIRED");
        assertError(put(GPU_MODELS_PATH + "/1", payload("NVIDIA H100", H100_PARAMETERS, VALID_SOURCE),
                login(FoundationSeedService.DEMO_MEMBER_USERNAME)), 403, "FORBIDDEN");

        assertThat(gpuModelCount()).isZero();
    }

    @Test
    void gateRunsBeforePayloadValidation() throws Exception {
        // 普通成员即使提交空名称，也先按 403 拒绝，不因入参非法改判 400。
        assertError(post(GPU_MODELS_PATH, payload("", "", VALID_SOURCE),
                login(FoundationSeedService.DEMO_MEMBER_USERNAME)), 403, "FORBIDDEN");
    }

    @Test
    void invalidNameParametersAndIdAreRejectedAsInput() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);

        assertError(post(GPU_MODELS_PATH, payload("", H100_PARAMETERS, VALID_SOURCE), adminSession),
                400, "INVALID_INPUT");
        assertError(post(GPU_MODELS_PATH, payload("NVIDIA H100", "  ", VALID_SOURCE), adminSession),
                400, "INVALID_INPUT");
        assertError(put(GPU_MODELS_PATH + "/abc", payload("NVIDIA H100", H100_PARAMETERS, VALID_SOURCE),
                adminSession), 400, "INVALID_INPUT");
        assertError(put(GPU_MODELS_PATH + "/0", payload("NVIDIA H100", H100_PARAMETERS, VALID_SOURCE),
                adminSession), 400, "INVALID_INPUT");

        // 超过 V6 列宽的名称与参数按入参不合法拒绝，不交给数据库报错。
        assertError(post(GPU_MODELS_PATH, payload("N".repeat(256), H100_PARAMETERS, VALID_SOURCE),
                adminSession), 400, "INVALID_INPUT");
        assertError(post(GPU_MODELS_PATH, payload("NVIDIA H100", "P".repeat(2049), VALID_SOURCE),
                adminSession), 400, "INVALID_INPUT");

        assertThat(gpuModelCount()).isZero();
    }

    /**
     * 结构校验口径下的不合规来源：非 http/https、非绝对地址、缺主机名、含空白（含首尾空白）或用户信息、超出列宽。
     */
    private List<String> invalidSources() {
        return List.of(
                "ftp://www.nvidia.com/zh-cn/data-center/h100/",
                "javascript:alert(1)",
                "data:text/plain,h100",
                "/zh-cn/data-center/h100/",
                "www.nvidia.com/zh-cn/data-center/h100/",
                "https://",
                "https://user:secret@www.nvidia.com/zh-cn/data-center/h100/",
                "https://www.nvidia.com/zh-cn/data center/h100/",
                " " + VALID_SOURCE,
                VALID_SOURCE + " ",
                "   ",
                "https://www.nvidia.com/" + "a".repeat(1100));
    }

    private long createGpuModel(String sessionId, String name, String parameters, String sourceUrl)
            throws Exception {
        HttpResponse<String> response = post(GPU_MODELS_PATH, payload(name, parameters, sourceUrl), sessionId);
        assertThat(response.statusCode()).as("准备数据应创建成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("gpuModelId").asLong();
    }

    private Map<String, Object> payload(String name, String parameters, String sourceUrl) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("parameters", parameters);
        if (sourceUrl != null) {
            body.put("sourceUrl", sourceUrl);
        }
        return body;
    }

    private Map<String, Object> gpuModelRow(long gpuModelId) {
        return jdbcTemplate.queryForMap(
                "SELECT name, parameters, source_url FROM gpu_model WHERE id = ?", gpuModelId);
    }

    private long gpuModelCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM gpu_model", Long.class);
        return count == null ? 0L : count;
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private HttpResponse<String> post(String path, Object body, String sessionId) throws Exception {
        return send("POST", path, body, sessionId);
    }

    private HttpResponse<String> put(String path, Object body, String sessionId) throws Exception {
        return send("PUT", path, body, sessionId);
    }

    private HttpResponse<String> send(String method, String path, Object body, String sessionId)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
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
        for (String cookie : response.headers().allValues("set-cookie")) {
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
