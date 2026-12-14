package com.computenexus.rentalhistory;

import com.computenexus.support.AccountSessionFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:rental-history-list;DB_CLOSE_DELAY=-1;MODE=MySQL")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RentalHistoryListTest {

    private static final String MEMBERS_PATH = "/api/v1/teams/%d/members";
    private static final String LIST_PATH = "/api/v1/teams/%d/rental-history";
    private static final Timestamp RECORDED_AT = Timestamp.valueOf("2026-01-02 00:00:00");

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private AccountSessionFixture accounts;
    private String ownerSession;
    private String memberSession;
    private long ownerId;
    private long memberId;
    private long teamId;
    private long projectId;
    private long offerId;

    @BeforeAll
    void prepareTeamAndOffer() throws Exception {
        accounts = new AccountSessionFixture(port, objectMapper);
        ownerId = accounts.register("list-owner");
        memberId = accounts.register("list-member");
        ownerSession = accounts.login("list-owner");
        memberSession = accounts.login("list-member");
        teamId = insertTeam("租借记录团队", ownerId);
        projectId = insertProject(teamId, "租借记录项目");
        addMember(teamId, "list-member", ownerSession);

        long platformId = insert("platform", Map.of("name", "租借记录平台",
                "source_url", "https://history.example", "quote_validity_hours", 24, "mainland_china_verified", true));
        long gpuModelId = insert("gpu_model", Map.of("name", "A100", "parameters", "80 GB",
                "source_url", "https://gpu.example/a100"));
        offerId = insert("offer", Map.of("platform_id", platformId, "gpu_model_id", gpuModelId,
                "gpu_count", 1, "configuration", "16 vCPU", "source_url", "https://history.example/a100",
                "rental_entry_url", "https://history.example/a100/rent", "entry_status", "CONFIRMED_AVAILABLE"));
    }

    @Test
    void preservesApplicationStatusAndShowsMissingExpenseAfterOfficialEntryRedirect() throws Exception {
        long rejected = insertApplication(teamId, projectId, memberId, "REJECTED", RECORDED_AT);
        long cancelled = insertApplication(teamId, projectId, memberId, "CANCELLED", RECORDED_AT);
        long approved = insertApplication(teamId, projectId, memberId, "APPROVED", RECORDED_AT);
        long ownerRecord = insertApplication(teamId, projectId, ownerId, "PENDING_APPROVAL", RECORDED_AT);

        HttpResponse<String> redirect = get("/api/v1/offers/" + offerId + "/rental-entry", memberSession);
        assertThat(redirect.statusCode()).isEqualTo(302);
        assertThat(redirect.headers().firstValue("Location")).contains("https://history.example/a100/rent");

        String path = LIST_PATH.formatted(teamId);
        JsonNode memberPage = page(get(path, memberSession));
        assertThat(ids(memberPage)).containsExactly(approved, cancelled, rejected);
        assertThat(memberPage.path("totalItems").asLong()).isEqualTo(3);
        assertThat(memberPage.path("page").asInt()).isEqualTo(1);
        assertThat(memberPage.path("pageSize").asInt()).isEqualTo(20);
        JsonNode items = memberPage.path("items");
        assertThat(items.get(0).path("status").asText()).isEqualTo("APPROVED");
        assertThat(items.get(1).path("status").asText()).isEqualTo("CANCELLED");
        assertThat(items.get(2).path("status").asText()).isEqualTo("REJECTED");
        for (JsonNode item : items) {
            assertThat(item.path("expenseStatusLabel").asText()).isEqualTo("尚无费用登记");
        }
        JsonNode ownerPage = page(get(path, ownerSession));
        assertThat(ids(ownerPage)).containsExactly(ownerRecord, approved, cancelled, rejected);
        assertThat(ownerPage.path("totalItems").asLong()).isEqualTo(4);
    }

    @Test
    void marksEveryListItemOfSimulatedTeamAndLeavesNormalTeamUnmarked() throws Exception {
        long simulatedTeam = insertTeam("演示租借团队", ownerId);
        jdbcTemplate.update("UPDATE team SET simulated_business_data = TRUE WHERE id = ?", simulatedTeam);
        long simulatedProject = insertProject(simulatedTeam, "演示项目");
        addMember(simulatedTeam, "list-member", ownerSession);
        long simulatedRecord = insertApplication(simulatedTeam, simulatedProject, memberId, "APPROVED", RECORDED_AT);
        long simulatedRejected = insertApplication(simulatedTeam, simulatedProject, memberId, "REJECTED", RECORDED_AT);

        JsonNode simulatedPage = page(get(LIST_PATH.formatted(simulatedTeam), ownerSession));
        assertThat(ids(simulatedPage)).containsExactlyInAnyOrder(simulatedRecord, simulatedRejected);
        assertThat(simulatedPage.path("totalItems").asLong()).isEqualTo(2);
        simulatedPage.path("items")
                .forEach(item -> assertThat(item.path("simulatedBusinessData").asBoolean()).isTrue());

        JsonNode normalPage = page(get(LIST_PATH.formatted(teamId), ownerSession));
        assertThat(normalPage.path("items")).isNotEmpty();
        normalPage.path("items")
                .forEach(item -> assertThat(item.path("simulatedBusinessData").asBoolean()).isFalse());
    }

    @Test
    void combinesFiltersAndPaginatesApplicationsOnceWithStableOrderAndTotal() throws Exception {
        long team = insertTeam("分页团队", ownerId);
        long project = insertProject(team, "筛选项目");
        long otherProject = insertProject(team, "其他项目");
        long alternateTeam = insertTeam("分页外部团队", ownerId);
        long alternateProject = insertProject(alternateTeam, "外部项目");
        long newest = insertApplication(team, project, memberId, "PENDING_EXPENSE_CONFIRMATION", RECORDED_AT);
        long tiedOlderId = insertApplication(team, project, memberId, "PENDING_EXPENSE_CONFIRMATION",
                Timestamp.valueOf("2026-01-01 00:00:00"));
        long tiedNewerId = insertApplication(team, project, memberId, "PENDING_EXPENSE_CONFIRMATION",
                Timestamp.valueOf("2026-01-01 00:00:00"));
        insertApplication(team, project, memberId, "REJECTED", RECORDED_AT);
        insertApplication(team, otherProject, memberId, "PENDING_EXPENSE_CONFIRMATION", RECORDED_AT);
        insertApplication(team, project, ownerId, "PENDING_EXPENSE_CONFIRMATION", RECORDED_AT);
        insertApplication(alternateTeam, alternateProject, memberId, "PENDING_EXPENSE_CONFIRMATION", RECORDED_AT);

        long expense = insert("expense", Map.of("application_id", newest, "registrar_account_id", memberId,
                "currency", "CNY", "actual_amount", 75, "status", "PENDING_REVISION",
                "recorded_at", RECORDED_AT));
        insert("expense_item", Map.of("expense_id", expense, "name", "算力", "amount", 60));
        insert("expense_item", Map.of("expense_id", expense, "name", "存储", "amount", 15));
        insert("expense_evidence", Map.of("expense_id", expense,
                "evidence_url", "https://history.example/receipt", "recorded_at", RECORDED_AT));

        String path = LIST_PATH.formatted(team);
        assertThat(page(get(path, ownerSession)).path("totalItems").asLong()).isEqualTo(6);
        String filtered = path + "?status=PENDING_EXPENSE_CONFIRMATION&projectId=" + project
                + "&applicantAccountId=" + memberId + "&pageSize=2";
        JsonNode first = page(get(filtered, ownerSession));
        assertThat(ids(first)).containsExactly(newest, tiedNewerId);
        assertThat(first.path("totalItems").asLong()).isEqualTo(3);
        assertThat(first.path("totalPages").asInt()).isEqualTo(2);
        assertThat(first.path("pageSize").asInt()).isEqualTo(2);
        assertThat(first.path("items").get(0).path("expenseStatus").asText()).isEqualTo("PENDING_REVISION");
        assertThat(first.path("items").get(0).hasNonNull("expenseStatusLabel")).isFalse();

        JsonNode second = page(get(filtered + "&page=2", ownerSession));
        assertThat(ids(second)).containsExactly(tiedOlderId);
        assertThat(second.path("page").asInt()).isEqualTo(2);
        assertThat(second.path("totalItems").asLong()).isEqualTo(3);
        assertThat(second.path("totalPages").asInt()).isEqualTo(2);

        JsonNode pastEnd = page(get(filtered + "&page=3", ownerSession));
        assertThat(ids(pastEnd)).isEmpty();
        assertThat(pastEnd.path("totalItems").asLong()).isEqualTo(3);
        assertThat(pastEnd.path("totalPages").asInt()).isEqualTo(2);
    }

    @Test
    void enforcesPathTeamAndCurrentMembershipEvenWithApplicantFilter() throws Exception {
        long team = insertTeam("权限团队", ownerId);
        long project = insertProject(team, "权限项目");
        long otherOwnerId = accounts.register("list-other-owner");
        String otherOwnerSession = accounts.login("list-other-owner");
        long otherTeam = insertTeam("跨团队", otherOwnerId);
        long otherProject = insertProject(otherTeam, "跨团队项目");
        long membership = addMember(team, "list-member", ownerSession);
        addMember(otherTeam, "list-member", otherOwnerSession);
        long memberRecord = insertApplication(team, project, memberId, "REJECTED", RECORDED_AT);
        long ownerRecord = insertApplication(team, project, ownerId, "CANCELLED", RECORDED_AT);
        long otherRecord = insertApplication(otherTeam, otherProject, memberId, "REJECTED", RECORDED_AT);

        String path = LIST_PATH.formatted(team);
        String ownFilter = "?applicantAccountId=" + memberId;
        JsonNode memberPage = page(get(path + ownFilter, memberSession));
        assertThat(ids(memberPage)).containsExactly(memberRecord);
        assertThat(memberPage.path("totalItems").asLong()).isEqualTo(1);
        assertThat(ids(page(get(LIST_PATH.formatted(otherTeam) + ownFilter, memberSession))))
                .containsExactly(otherRecord);
        assertError(get(path + "?applicantAccountId=" + ownerId, memberSession), 404, "TEAM_NOT_FOUND");
        assertError(get(path + ownFilter, otherOwnerSession), 404, "TEAM_NOT_FOUND");
        assertError(get(LIST_PATH.formatted(otherTeam) + ownFilter, ownerSession), 404, "TEAM_NOT_FOUND");
        assertError(get(path, null), 401, "AUTH_REQUIRED");

        String removalPath = MEMBERS_PATH.formatted(team) + "/" + membership + "/removal";
        assertThat(send(request(removalPath, ownerSession).POST(HttpRequest.BodyPublishers.noBody())).statusCode())
                .isEqualTo(200);
        assertError(get(path, memberSession), 404, "TEAM_NOT_FOUND");
        assertThat(ids(page(get(path, ownerSession)))).containsExactly(ownerRecord, memberRecord);
        assertThat(ids(page(get(path + ownFilter, ownerSession)))).containsExactly(memberRecord);
    }

    @Test
    void rejectsInvalidFiltersAndEnforcesPageSizeLimit() throws Exception {
        String path = LIST_PATH.formatted(teamId);
        assertThat(page(get(path + "?pageSize=100", ownerSession)).path("pageSize").asInt()).isEqualTo(100);
        for (String query : List.of("?pageSize=101", "?page=0", "?status=INVALID",
                "?projectId=-1", "?applicantAccountId=abc")) {
            assertError(get(path + query, ownerSession), 400, "INVALID_INPUT");
        }
        assertError(get(LIST_PATH.formatted(0), ownerSession), 400, "INVALID_INPUT");
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo(code);
        assertThat(body.path("message").asText()).isNotBlank();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private long insertTeam(String name, long owner) {
        return insert("team", Map.of("name", name, "owner_account_id", owner));
    }

    private long insertProject(long team, String name) {
        return insert("project", Map.of("name", name, "team_id", team));
    }

    private long addMember(long team, String username, String session) throws Exception {
        HttpRequest.Builder request = request(MEMBERS_PATH.formatted(team), session);
        HttpResponse<String> response = send(request.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(Map.of("username", username)))));
        assertThat(response.statusCode()).isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("id").asLong();
    }

    private long insertApplication(long team, long project, long applicant, String status, Timestamp recordedAt) {
        return insert("compute_application", Map.of(
                "team_id", team, "project_id", project, "offer_id", offerId,
                "applicant_account_id", applicant, "handler_account_id", applicant,
                "requested_amount", 100, "currency", "CNY", "rental_duration_hours", 1,
                "status", status, "recorded_at", recordedAt));
    }

    private long insert(String table, Map<String, ?> columns) {
        return new SimpleJdbcInsert(jdbcTemplate).withTableName(table)
                .usingColumns(columns.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id").executeAndReturnKey(columns).longValue();
    }

    private HttpResponse<String> get(String path, String session) throws Exception {
        return send(request(path, session).GET());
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

    private JsonNode page(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(200);
        return objectMapper.readTree(response.body()).path("data");
    }

    private List<Long> ids(JsonNode page) {
        List<Long> ids = new ArrayList<>();
        page.path("items").forEach(item -> ids.add(item.path("applicationId").asLong()));
        return ids;
    }
}
