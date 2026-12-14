package com.computenexus.rentalhistory;

import com.computenexus.common.BizException;
import com.computenexus.common.Result;
import com.computenexus.service.RentalHistoryAccessService;
import com.computenexus.support.AccountSessionFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:rental-history-access;DB_CLOSE_DELAY=-1;MODE=MySQL")
@Import(RentalHistoryAccessTest.AccessController.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RentalHistoryAccessTest {

    private static final String ACCESS_PATH = "/test/rental-history-access";
    private static final String MEMBERS_PATH = "/api/v1/teams/%d/members";

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private AccountSessionFixture accounts;
    private long teamId;
    private long otherTeamId;
    private long otherMemberId;
    private long membershipId;
    private long applicationId;
    private long otherApplicationId;
    private String ownerSession;
    private String otherOwnerSession;
    private String memberSession;
    private String otherMemberSession;

    @BeforeAll
    void prepareRecordsAndLogin() throws Exception {
        accounts = new AccountSessionFixture(port, objectMapper);
        long ownerId = accounts.register("history-owner");
        long otherOwnerId = accounts.register("history-other-owner");
        long memberId = accounts.register("history-member");
        otherMemberId = accounts.register("history-other-member");
        teamId = insert("team", Map.of("name", "租借记录团队", "owner_account_id", ownerId));
        otherTeamId = insert("team", Map.of("name", "其他团队", "owner_account_id", otherOwnerId));
        long projectId = insert("project", Map.of("name", "租借记录项目", "team_id", teamId));

        ownerSession = accounts.login("history-owner");
        otherOwnerSession = accounts.login("history-other-owner");
        membershipId = addMember("history-member");
        addMember("history-other-member");
        memberSession = accounts.login("history-member");
        otherMemberSession = accounts.login("history-other-member");

        long platformId = insert("platform", Map.of("name", "租借记录平台",
                "source_url", "https://history.example", "quote_validity_hours", 24));
        long gpuModelId = insert("gpu_model", Map.of("name", "A100", "parameters", "80 GB",
                "source_url", "https://gpu.example/a100"));
        long offerId = insert("offer", Map.of("platform_id", platformId, "gpu_model_id", gpuModelId,
                "gpu_count", 1, "configuration", "16 vCPU", "source_url", "https://history.example/a100",
                "rental_entry_url", "https://history.example/a100/rent", "entry_status", "CONFIRMED_AVAILABLE"));
        applicationId = insertApplication(projectId, offerId, memberId);
        otherApplicationId = insertApplication(projectId, offerId, otherMemberId);
    }

    @Test
    void detailRequiresCurrentMembershipAndRespectsApplicantAndTeam() throws Exception {
        String detailPath = detailPath(teamId, applicationId);
        assertAllowed(get(detailPath, memberSession), applicationId);
        assertError(get(detailPath, otherMemberSession), 404, "RENTAL_RECORD_NOT_FOUND");
        assertAllowed(get(detailPath, ownerSession), applicationId);
        assertAllowed(get(detailPath(teamId, otherApplicationId), ownerSession), otherApplicationId);
        assertError(get(detailPath, otherOwnerSession), 404, "RENTAL_RECORD_NOT_FOUND");
        assertError(get(detailPath(otherTeamId, applicationId), otherOwnerSession), 404, "RENTAL_RECORD_NOT_FOUND");
        assertError(get(detailPath(otherTeamId, applicationId), ownerSession), 404, "RENTAL_RECORD_NOT_FOUND");
        assertError(get(detailPath, null), 401, "AUTH_REQUIRED");

        String removalPath = MEMBERS_PATH.formatted(teamId) + "/" + membershipId + "/removal";
        HttpResponse<String> removal = post(removalPath, ownerSession, "");
        assertThat(removal.statusCode()).isEqualTo(200);
        assertThat(data(removal).path("status").asText()).isEqualTo("REMOVED");
        assertError(get(detailPath, memberSession), 404, "RENTAL_RECORD_NOT_FOUND");
        assertError(get(ACCESS_PATH + "/" + teamId, memberSession), 404, "TEAM_NOT_FOUND");
        assertAllowed(get(detailPath, ownerSession), applicationId);
    }

    @Test
    void listScopeConstrainsMembersToThemselves() throws Exception {
        String listPath = ACCESS_PATH + "/" + teamId;
        HttpResponse<String> member = get(listPath, otherMemberSession);
        assertThat(member.statusCode()).isEqualTo(200);
        assertThat(data(member).path("applicantAccountId").asLong()).isEqualTo(otherMemberId);

        HttpResponse<String> owner = get(listPath, ownerSession);
        assertThat(owner.statusCode()).isEqualTo(200);
        assertThat(data(owner).path("applicantAccountId").isNull()).isTrue();

        assertError(get(listPath, otherOwnerSession), 404, "TEAM_NOT_FOUND");
        assertError(get(listPath, null), 401, "AUTH_REQUIRED");
    }

    private long addMember(String username) throws Exception {
        HttpResponse<String> response = post(MEMBERS_PATH.formatted(teamId), ownerSession,
                objectMapper.writeValueAsString(Map.of("username", username)));
        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(data(response).path("status").asText()).isEqualTo("ACTIVE");
        return data(response).path("id").asLong();
    }

    private long insertApplication(long projectId, long offerId, long applicantId) {
        return insert("compute_application", Map.of(
                "team_id", teamId, "project_id", projectId, "offer_id", offerId,
                "applicant_account_id", applicantId, "handler_account_id", applicantId,
                "requested_amount", 100, "currency", "CNY", "rental_duration_hours", 1,
                "status", "PENDING_APPROVAL", "recorded_at", Timestamp.valueOf("2026-01-01 00:00:00")));
    }

    private long insert(String table, Map<String, ?> columns) {
        return new SimpleJdbcInsert(jdbcTemplate).withTableName(table)
                .usingColumns(columns.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id").executeAndReturnKey(columns).longValue();
    }

    private String detailPath(long teamId, long applicationId) {
        return ACCESS_PATH + "/" + teamId + "/" + applicationId;
    }

    private HttpResponse<String> get(String path, String session) throws Exception {
        return send(request(path, session).GET());
    }

    private HttpResponse<String> post(String path, String session, String body) throws Exception {
        return send(request(path, session).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private HttpRequest.Builder request(String path, String session) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(accounts.url(path)));
        if (session != null) {
            request.header("Cookie", "JSESSIONID=" + session);
        }
        return request;
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response) throws Exception {
        return objectMapper.readTree(response.body()).path("data");
    }

    private void assertAllowed(HttpResponse<String> response, long id) throws Exception {
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(data(response).asLong()).isEqualTo(id);
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    /** 通过真实 HTTP 会话调用本票的权限服务。 */
    @TestComponent
    @RestController
    static class AccessController {

        private final RentalHistoryAccessService accessService;

        AccessController(RentalHistoryAccessService accessService) {
            this.accessService = accessService;
        }

        @GetMapping(ACCESS_PATH + "/{teamId}")
        Result<ListScope> list(@PathVariable long teamId, HttpServletRequest request) {
            return Result.success(new ListScope(accessService.requireListApplicantFilter(teamId, request)));
        }

        @GetMapping(ACCESS_PATH + "/{teamId}/{applicationId}")
        Result<Long> detail(@PathVariable long teamId, @PathVariable long applicationId,
                            HttpServletRequest request) {
            return Result.success(accessService.requireRecord(teamId, applicationId, request).getId());
        }

        @ExceptionHandler(BizException.class)
        ResponseEntity<Result<Void>> failure(BizException exception) {
            return ResponseEntity.status(exception.getErrorCode().getHttpStatus())
                    .body(Result.failure(exception.getErrorCode(), exception.getMessage()));
        }

        record ListScope(Long applicantAccountId) {
        }
    }
}
