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
 * 05 票验收：管理员维护专业评测，并关联到已有 GPU 型号。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，身份来自真实登录：先经 foundation/06 的正式种子入口
 * {@link FoundationSeedService#load(String)} 写入演示账号，再用登录取得的会话 Cookie 请求接口。
 * 演示密码运行时随机生成，仓库中不保存可复用口令。
 *
 * <p>专业评测的查询验收以数据库为准：每条用例在接口返回后按编号回查
 * {@code benchmark} 的 GPU 型号、来源链接、测试任务、测试条件与评测结果，
 * 不只依赖响应体自证。唯一组合按规格第 3 节「来源链接 + GPU 型号 + 测试任务 + 测试条件」判定。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BenchmarkMaintenanceTest {

    /** 本次运行随机生成的演示密码，只存在于测试进程内。 */
    private static final String DEMO_PASSWORD = "benchmark-maintenance-" + UUID.randomUUID();

    private static final String BENCHMARKS_PATH = "/api/v1/admin/benchmarks";

    private static final String GPU_MODELS_PATH = "/api/v1/admin/gpu-models";

    private static final String H100_SOURCE = "https://www.nvidia.com/zh-cn/data-center/h100/";

    private static final String H200_SOURCE = "https://www.nvidia.com/zh-cn/data-center/h200/";

    private static final String H100_PARAMETERS = "显存 80GB HBM3；FP16 989 TFLOPS；功耗 700W";

    private static final String H200_PARAMETERS = "显存 141GB HBM3e；FP16 989 TFLOPS；功耗 700W";

    /** 专业评测的来源是评测发布页，与 GPU 型号的厂商规格页不是同一类页面。 */
    private static final String BENCHMARK_SOURCE = "https://mlcommons.org/benchmarks/training/";

    private static final String TEST_TASK = "MLPerf Training 4.0 ResNet-50";

    private static final String TEST_CONDITION = "单卡 H100 SXM 80GB，FP16，batch size 512";

    private static final String TEST_RESULT = "吞吐 42.1 samples/s；相对基线加速比 1.00x";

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
        jdbcTemplate.update("DELETE FROM benchmark");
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
    void adminCreatesBenchmarkAndDatabaseKeepsAllFields() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, H100_SOURCE);

        HttpResponse<String> response = post(BENCHMARKS_PATH,
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, TEST_RESULT),
                adminSession);

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");

        JsonNode data = body.path("data");
        long benchmarkId = data.path("benchmarkId").asLong();
        assertThat(benchmarkId).isPositive();
        assertThat(data.path("gpuModelId").asLong()).isEqualTo(gpuModelId);
        assertThat(data.path("sourceUrl").asText()).isEqualTo(BENCHMARK_SOURCE);
        assertThat(data.path("testTask").asText()).isEqualTo(TEST_TASK);
        assertThat(data.path("testCondition").asText()).isEqualTo(TEST_CONDITION);
        assertThat(data.path("testResult").asText()).isEqualTo(TEST_RESULT);

        // 数据库回查：来源链接、测试任务、测试条件与评测结果全部落库。
        Map<String, Object> row = benchmarkRow(benchmarkId);
        assertThat(((Number) row.get("GPU_MODEL_ID")).longValue()).isEqualTo(gpuModelId);
        assertThat(row.get("SOURCE_URL")).isEqualTo(BENCHMARK_SOURCE);
        assertThat(row.get("TEST_TASK")).isEqualTo(TEST_TASK);
        assertThat(row.get("TEST_CONDITION")).isEqualTo(TEST_CONDITION);
        assertThat(row.get("TEST_RESULT")).isEqualTo(TEST_RESULT);
        assertThat(benchmarkCount()).isEqualTo(1);
    }

    @Test
    void benchmarkIsLinkedToExistingGpuModel() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, H100_SOURCE);

        long benchmarkId = createBenchmark(adminSession, gpuModelId, BENCHMARK_SOURCE, TEST_TASK,
                TEST_CONDITION, TEST_RESULT);

        // 关联关系以数据库连接结果为准：评测记录指向本次登记的那条 GPU 型号。
        String linkedGpuModelName = jdbcTemplate.queryForObject(
                "SELECT g.name FROM benchmark b JOIN gpu_model g ON g.id = b.gpu_model_id WHERE b.id = ?",
                String.class, benchmarkId);
        assertThat(linkedGpuModelName).isEqualTo("NVIDIA H100");
    }

    @Test
    void adminUpdatesBenchmarkInPlace() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, H100_SOURCE);
        long benchmarkId = createBenchmark(adminSession, gpuModelId, BENCHMARK_SOURCE, TEST_TASK,
                TEST_CONDITION, TEST_RESULT);

        String updatedCondition = "单卡 H100 SXM 80GB，BF16，batch size 256";
        String updatedResult = "吞吐 38.4 samples/s；相对基线加速比 0.91x";
        HttpResponse<String> response = put(BENCHMARKS_PATH + "/" + benchmarkId,
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, updatedCondition, updatedResult),
                adminSession);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");

        JsonNode data = body.path("data");
        assertThat(data.path("benchmarkId").asLong()).isEqualTo(benchmarkId);
        assertThat(data.path("testCondition").asText()).isEqualTo(updatedCondition);
        assertThat(data.path("testResult").asText()).isEqualTo(updatedResult);

        // 更新是原位覆盖：编号与记录数量不变，旧条件不再存在。
        Map<String, Object> row = benchmarkRow(benchmarkId);
        assertThat(((Number) row.get("GPU_MODEL_ID")).longValue()).isEqualTo(gpuModelId);
        assertThat(row.get("SOURCE_URL")).isEqualTo(BENCHMARK_SOURCE);
        assertThat(row.get("TEST_TASK")).isEqualTo(TEST_TASK);
        assertThat(row.get("TEST_CONDITION")).isEqualTo(updatedCondition);
        assertThat(row.get("TEST_RESULT")).isEqualTo(updatedResult);
        assertThat(benchmarkCount()).isEqualTo(1);
        assertThat(benchmarkCountByCondition(TEST_CONDITION)).isZero();
    }

    @Test
    void duplicateCombinationOnCreateIsRejected() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, H100_SOURCE);
        long existingId = createBenchmark(adminSession, gpuModelId, BENCHMARK_SOURCE, TEST_TASK,
                TEST_CONDITION, TEST_RESULT);

        // 唯一组合相同、仅评测结果不同：按规格视为重复提交，拒绝写入。
        HttpResponse<String> response = post(BENCHMARKS_PATH,
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, "另一份评测结果"),
                adminSession);

        assertError(response, 409, "DUPLICATE_RECORD");
        assertThat(benchmarkCount()).isEqualTo(1);
        assertThat(benchmarkRow(existingId).get("TEST_RESULT")).isEqualTo(TEST_RESULT);
    }

    @Test
    void duplicateCombinationOnUpdateIsRejectedAndOtherRecordKept() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, H100_SOURCE);
        createBenchmark(adminSession, gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, TEST_RESULT);

        String otherTask = "MLPerf Inference 4.0 BERT";
        String otherCondition = "单卡 H100 SXM 80GB，INT8，batch size 64";
        long otherId = createBenchmark(adminSession, gpuModelId, BENCHMARK_SOURCE, otherTask,
                otherCondition, "吞吐 1200 samples/s");

        // 把第二条改成第一条的组合：拒绝，且两条记录都保持原值。
        HttpResponse<String> response = put(BENCHMARKS_PATH + "/" + otherId,
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, "被覆盖的结果"),
                adminSession);

        assertError(response, 409, "DUPLICATE_RECORD");
        assertThat(benchmarkCount()).isEqualTo(2);
        Map<String, Object> otherRow = benchmarkRow(otherId);
        assertThat(otherRow.get("TEST_TASK")).isEqualTo(otherTask);
        assertThat(otherRow.get("TEST_CONDITION")).isEqualTo(otherCondition);
        assertThat(otherRow.get("TEST_RESULT")).isEqualTo("吞吐 1200 samples/s");
    }

    @Test
    void sameTaskAndConditionOnAnotherGpuModelIsAccepted() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long h100Id = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, H100_SOURCE);
        long h200Id = createGpuModel(adminSession, "NVIDIA H200", H200_PARAMETERS, H200_SOURCE);

        createBenchmark(adminSession, h100Id, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, TEST_RESULT);

        // GPU 型号是唯一组合的一部分：换型号后同一测试任务与条件可另行登记。
        HttpResponse<String> response = post(BENCHMARKS_PATH,
                payload(h200Id, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, "吞吐 61.7 samples/s"),
                adminSession);

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(benchmarkCount()).isEqualTo(2);
    }

    @Test
    void sameCombinationFromAnotherSourceIsAccepted() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, H100_SOURCE);

        createBenchmark(adminSession, gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, TEST_RESULT);

        // 来源链接也是唯一组合的一部分：另一份独立评测可另行登记同一任务与条件。
        String secondSource = "https://www.phoronix.com/review/nvidia-h100-benchmarks";
        HttpResponse<String> response = post(BENCHMARKS_PATH,
                payload(gpuModelId, secondSource, TEST_TASK, TEST_CONDITION, "吞吐 41.8 samples/s"),
                adminSession);

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(benchmarkCount()).isEqualTo(2);
    }

    @Test
    void benchmarkMustReferenceExistingGpuModel() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);

        HttpResponse<String> response = post(BENCHMARKS_PATH,
                payload(999_999L, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, TEST_RESULT),
                adminSession);

        assertError(response, 404, "GPU_MODEL_NOT_FOUND");
        assertThat(benchmarkCount()).isZero();
    }

    @Test
    void unknownBenchmarkOnUpdateReturnsNotFound() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, H100_SOURCE);

        HttpResponse<String> response = put(BENCHMARKS_PATH + "/999999",
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, TEST_RESULT),
                adminSession);

        assertError(response, 404, "BENCHMARK_NOT_FOUND");
        assertThat(benchmarkCount()).isZero();
    }

    @Test
    void invalidSourceIsRejectedWithoutWriting() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, H100_SOURCE);

        for (String invalidSource : invalidSources()) {
            HttpResponse<String> response = post(BENCHMARKS_PATH,
                    payload(gpuModelId, invalidSource, TEST_TASK, TEST_CONDITION, TEST_RESULT), adminSession);

            assertError(response, 422, "INVALID_SOURCE");
        }

        // 缺少来源链接同样按来源不合规拒绝：评测结果必须可回溯到原始公开页面。
        Map<String, Object> missingSource = payload(gpuModelId, null, TEST_TASK, TEST_CONDITION, TEST_RESULT);
        missingSource.remove("sourceUrl");
        assertError(post(BENCHMARKS_PATH, missingSource, adminSession), 422, "INVALID_SOURCE");

        assertThat(benchmarkCount()).isZero();

        // 更新入口同样先校验来源：不合规时原记录不被覆盖。
        long benchmarkId = createBenchmark(adminSession, gpuModelId, BENCHMARK_SOURCE, TEST_TASK,
                TEST_CONDITION, TEST_RESULT);
        HttpResponse<String> updateResponse = put(BENCHMARKS_PATH + "/" + benchmarkId,
                payload(gpuModelId, "ftp://mlcommons.org/benchmarks/", TEST_TASK, TEST_CONDITION, "被覆盖的结果"),
                adminSession);

        assertError(updateResponse, 422, "INVALID_SOURCE");
        Map<String, Object> row = benchmarkRow(benchmarkId);
        assertThat(row.get("SOURCE_URL")).isEqualTo(BENCHMARK_SOURCE);
        assertThat(row.get("TEST_RESULT")).isEqualTo(TEST_RESULT);
        assertThat(benchmarkCount()).isEqualTo(1);
    }

    @Test
    void anonymousAndNonAdminCannotWrite() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, H100_SOURCE);
        long benchmarkId = createBenchmark(adminSession, gpuModelId, BENCHMARK_SOURCE, TEST_TASK,
                TEST_CONDITION, TEST_RESULT);

        // 未登录：401 AUTH_REQUIRED，不写入。
        assertError(post(BENCHMARKS_PATH,
                payload(gpuModelId, BENCHMARK_SOURCE, "未授权任务", TEST_CONDITION, TEST_RESULT), null),
                401, "AUTH_REQUIRED");
        assertError(put(BENCHMARKS_PATH + "/" + benchmarkId,
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, "未授权结果"), null),
                401, "AUTH_REQUIRED");

        // 普通成员与仅有团队负责人身份：403 FORBIDDEN，不写入。
        String memberSession = login(FoundationSeedService.DEMO_MEMBER_USERNAME);
        String ownerSession = login(FoundationSeedService.DEMO_OWNER_USERNAME);
        assertError(post(BENCHMARKS_PATH,
                payload(gpuModelId, BENCHMARK_SOURCE, "未授权任务", TEST_CONDITION, TEST_RESULT), memberSession),
                403, "FORBIDDEN");
        assertError(post(BENCHMARKS_PATH,
                payload(gpuModelId, BENCHMARK_SOURCE, "未授权任务", TEST_CONDITION, TEST_RESULT), ownerSession),
                403, "FORBIDDEN");
        assertError(put(BENCHMARKS_PATH + "/" + benchmarkId,
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, "未授权结果"), memberSession),
                403, "FORBIDDEN");
        assertError(put(BENCHMARKS_PATH + "/" + benchmarkId,
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, "未授权结果"), ownerSession),
                403, "FORBIDDEN");

        assertThat(benchmarkCount()).isEqualTo(1);
        assertThat(benchmarkRow(benchmarkId).get("TEST_RESULT")).isEqualTo(TEST_RESULT);
    }

    @Test
    void gateRunsBeforePayloadValidation() throws Exception {
        // 普通成员即使提交空来源与空字段，也先按 403 拒绝，不因入参非法改判 400 或 422。
        assertError(post(BENCHMARKS_PATH, payload(null, null, "", "", ""),
                login(FoundationSeedService.DEMO_MEMBER_USERNAME)), 403, "FORBIDDEN");
    }

    @Test
    void invalidFieldsAndIdsAreRejectedAsInput() throws Exception {
        String adminSession = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
        long gpuModelId = createGpuModel(adminSession, "NVIDIA H100", H100_PARAMETERS, H100_SOURCE);

        // 测试任务、测试条件与评测结果都是回查条件与结果的必需字段。
        assertError(post(BENCHMARKS_PATH, payload(gpuModelId, BENCHMARK_SOURCE, "", TEST_CONDITION, TEST_RESULT),
                adminSession), 400, "INVALID_INPUT");
        assertError(post(BENCHMARKS_PATH, payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, "  ", TEST_RESULT),
                adminSession), 400, "INVALID_INPUT");
        assertError(post(BENCHMARKS_PATH, payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, null),
                adminSession), 400, "INVALID_INPUT");

        // GPU 型号缺失或不是正整数：按入参不合法拒绝，而不是落到 500 或外键错误。
        assertError(post(BENCHMARKS_PATH, payload(null, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, TEST_RESULT),
                adminSession), 400, "INVALID_INPUT");
        assertError(post(BENCHMARKS_PATH, payload("abc", BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, TEST_RESULT),
                adminSession), 400, "INVALID_INPUT");
        assertError(post(BENCHMARKS_PATH, payload(0L, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, TEST_RESULT),
                adminSession), 400, "INVALID_INPUT");

        // 编号解析沿用既有入口口径。
        assertError(put(BENCHMARKS_PATH + "/abc",
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, TEST_RESULT), adminSession),
                400, "INVALID_INPUT");
        assertError(put(BENCHMARKS_PATH + "/0",
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, TEST_RESULT), adminSession),
                400, "INVALID_INPUT");

        // 超过列宽的内容按入参不合法拒绝，不交给数据库报 500。
        assertError(post(BENCHMARKS_PATH,
                payload(gpuModelId, BENCHMARK_SOURCE, "T".repeat(256), TEST_CONDITION, TEST_RESULT), adminSession),
                400, "INVALID_INPUT");
        assertError(post(BENCHMARKS_PATH,
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, "C".repeat(1025), TEST_RESULT), adminSession),
                400, "INVALID_INPUT");
        assertError(post(BENCHMARKS_PATH,
                payload(gpuModelId, BENCHMARK_SOURCE, TEST_TASK, TEST_CONDITION, "R".repeat(2049)), adminSession),
                400, "INVALID_INPUT");

        assertThat(benchmarkCount()).isZero();
    }

    /**
     * 结构校验口径下的不合规来源：非 http/https、非绝对地址、缺主机名、含空白（含首尾空白）或用户信息、超出列宽。
     */
    private List<String> invalidSources() {
        return List.of(
                "ftp://mlcommons.org/benchmarks/training/",
                "javascript:alert(1)",
                "data:text/plain,benchmark",
                "/benchmarks/training/",
                "mlcommons.org/benchmarks/training/",
                "https://",
                "https://user:secret@mlcommons.org/benchmarks/training/",
                "https://mlcommons.org/bench marks/training/",
                " " + BENCHMARK_SOURCE,
                BENCHMARK_SOURCE + " ",
                "   ",
                "https://mlcommons.org/" + "a".repeat(1100));
    }

    private long createGpuModel(String sessionId, String name, String parameters, String sourceUrl)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("parameters", parameters);
        body.put("sourceUrl", sourceUrl);
        HttpResponse<String> response = post(GPU_MODELS_PATH, body, sessionId);
        assertThat(response.statusCode()).as("准备 GPU 型号应创建成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("gpuModelId").asLong();
    }

    private long createBenchmark(String sessionId, long gpuModelId, String sourceUrl, String testTask,
                                 String testCondition, String testResult) throws Exception {
        HttpResponse<String> response = post(BENCHMARKS_PATH,
                payload(gpuModelId, sourceUrl, testTask, testCondition, testResult), sessionId);
        assertThat(response.statusCode()).as("准备专业评测应创建成功").isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("benchmarkId").asLong();
    }

    /**
     * 请求体：GPU 型号按字符串传，缺省键表示「未提供」，用于区分缺失与非法两种入参。
     */
    private Map<String, Object> payload(Object gpuModelId, String sourceUrl, String testTask,
                                        String testCondition, String testResult) {
        Map<String, Object> body = new HashMap<>();
        if (gpuModelId != null) {
            body.put("gpuModelId", String.valueOf(gpuModelId));
        }
        if (sourceUrl != null) {
            body.put("sourceUrl", sourceUrl);
        }
        body.put("testTask", testTask);
        body.put("testCondition", testCondition);
        body.put("testResult", testResult);
        return body;
    }

    private Map<String, Object> benchmarkRow(long benchmarkId) {
        return jdbcTemplate.queryForMap(
                "SELECT gpu_model_id, source_url, test_task, test_condition, test_result FROM benchmark WHERE id = ?",
                benchmarkId);
    }

    private long benchmarkCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM benchmark", Long.class);
        return count == null ? 0L : count;
    }

    private long benchmarkCountByCondition(String testCondition) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM benchmark WHERE test_condition = ?", Long.class, testCondition);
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
