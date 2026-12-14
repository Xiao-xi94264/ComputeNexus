package com.computenexus.recommendations;

import com.computenexus.support.AccountSessionFixture;
import com.computenexus.support.RecommendationFixtures;
import com.fasterxml.jackson.databind.DeserializationFeature;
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
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConfirmedConstraintChangeTest {

    private static final String PATH = "/api/v1/recommendation-requests";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient client = HttpClient.newHttpClient();

    private RecommendationFixtures fixtures;

    private AccountSessionFixture accounts;

    private String owner;

    @BeforeEach
    void prepare() throws Exception {
        fixtures = new RecommendationFixtures(jdbcTemplate);
        fixtures.cleanAll();
        accounts = new AccountSessionFixture(port, objectMapper);
        accounts.register("constraint-owner");
        owner = accounts.login("constraint-owner");
    }

    @AfterEach
    void clean() {
        fixtures.cleanAll();
    }

    @Test
    void confirmedCostChangeRescreensWithUnchangedBudgetCardCountAndSortOrder() throws Exception {
        var expensive = offer(2, "14"); // 280
        var higher = offer(2, "12"); // 240
        var lower = offer(2, "11"); // 220
        var wrongCardCount = offer(1, "6");
        JsonNode original = create("""
                {"content":"两张卡训练","mustSatisfyConditions":{"gpuCount":2,"maxTotalCost":200},
                 "sortPreferences":[{"type":"LOWEST_TOTAL_COST"}],
                 "rentalDurationHours":10,"budgetAmount":250,"currency":"CNY"}
                """);
        assertThat(original.path("status").asText()).isEqualTo("NO_MATCH");
        assertThat(original.path("alternatives")).hasSize(4);
        String path = requestPath(original);

        JsonNode changed = expect(post(path + "/constraint-changes",
                """
                {"confirmed":true,"changes":{"maxTotalCost":300}}
                """, owner), 200).path("data");

        assertThat(changed.path("status").asText()).isEqualTo("MATCHED");
        assertThat(changed.at("/mustSatisfyConditions/maxTotalCost").asInt()).isEqualTo(300);
        assertThat(changed.at("/mustSatisfyConditions/gpuCount")).isEqualTo(original.at("/mustSatisfyConditions/gpuCount"));
        assertThat(changed.path("budgetAmount")).isEqualTo(original.path("budgetAmount"));
        assertThat(changed.path("sortPreferences")).isEqualTo(original.path("sortPreferences"));
        assertThat(changed.path("recommendationResults")).extracting(result -> result.path("offerId").asLong())
                .containsExactly(lower.id(), higher.id())
                .doesNotContain(expensive.id(), wrongCardCount.id());
        JsonNode history = changed.at("/constraintChangeHistory/0");
        assertThat(history.at("/previousConditions/maxTotalCost").asInt()).isEqualTo(200);
        assertThat(history.at("/confirmedChanges/maxTotalCost").asInt()).isEqualTo(300);
        assertThat(history.path("previousAlternatives")).isEqualTo(original.path("alternatives"));
        assertThat(detail(path)).isEqualTo(changed);
    }

    @Test
    void explicitBudgetChangeCanFollowAnotherNoMatch() throws Exception {
        var offer = offer(2, "14");
        JsonNode original = create("""
                {"content":"两张卡训练","mustSatisfyConditions":{"gpuCount":2,"maxTotalCost":200},
                 "rentalDurationHours":10,"budgetAmount":250,"currency":"CNY"}
                """);
        String path = requestPath(original);
        JsonNode stillUnmatched = expect(post(path + "/constraint-changes", """
                {"confirmed":true,"changes":{"maxTotalCost":300}}
                """, owner), 200).path("data");

        assertThat(stillUnmatched.path("status").asText()).isEqualTo("NO_MATCH");
        assertThat(stillUnmatched.at("/alternatives/0/offerId").asLong()).isEqualTo(offer.id());
        assertThat(stillUnmatched.path("noMatchReasons")).extracting(reason -> reason.path("field").asText())
                .containsExactly("budgetAmount");
        assertThat(detail(path)).isEqualTo(stillUnmatched);
        JsonNode repeated = expect(post(path + "/constraint-changes", """
                {"confirmed":true,"changes":{"maxTotalCost":300.00}}
                """, owner), 422);
        assertThat(repeated.path("code").asText()).isEqualTo("INVALID_CONDITION");
        assertThat(detail(path)).isEqualTo(stillUnmatched);

        JsonNode matched = expect(post(path + "/constraint-changes", """
                {"confirmed":true,"changes":{"budgetAmount":300}}
                """, owner), 200).path("data");
        assertThat(matched.path("status").asText()).isEqualTo("MATCHED");
        assertThat(matched.path("budgetAmount").asInt()).isEqualTo(300);
        assertThat(matched.path("currency").asText()).isEqualTo("CNY");
        assertThat(matched.at("/recommendationResults/0/offerId").asLong()).isEqualTo(offer.id());
        assertThat(matched.path("constraintChangeHistory")).hasSize(2);
        assertThat(matched.at("/constraintChangeHistory/1/previousAlternatives"))
                .isEqualTo(stillUnmatched.path("alternatives"));
    }

    @Test
    void explicitNullRemovesOnlyTheMemoryLimit() throws Exception {
        offer(2, "10");
        JsonNode original = create("""
                {"content":"训练","mustSatisfyConditions":{"gpuCount":2,"minGpuMemoryGb":"24GB"},
                 "rentalDurationHours":10,"budgetAmount":250,"currency":"CNY"}
                """);
        assertThat(original.path("status").asText()).isEqualTo("NO_MATCH");

        String path = requestPath(original);
        JsonNode changed = expect(post(path + "/constraint-changes", """
                {"confirmed":true,"changes":{"minGpuMemoryGb":null}}
                """, owner), 200).path("data");
        assertThat(changed.path("status").asText()).isEqualTo("MATCHED");
        assertThat(changed.at("/mustSatisfyConditions/gpuCount").asInt()).isEqualTo(2);
        assertThat(changed.path("mustSatisfyConditions").has("minGpuMemoryGb")).isFalse();
        assertThat(changed.at("/constraintChangeHistory/0/confirmedChanges/minGpuMemoryGb").isNull()).isTrue();
        assertThat(detail(path)).isEqualTo(changed);
    }

    @Test
    void historicalAlternativeKeepsTheScreenedConfigurationAndUpdatesEntryVisibility() throws Exception {
        var candidate = offer(2, "10");
        JsonNode original = create("""
                {"content":"训练","mustSatisfyConditions":{"gpuCount":3},
                 "rentalDurationHours":10,"budgetAmount":250,"currency":"CNY"}
                """);
        String path = requestPath(original);
        JsonNode changed = expect(post(path + "/constraint-changes", """
                {"confirmed":true,"changes":{"gpuCount":2}}
                """, owner), 200).path("data");
        JsonNode archived = changed.at("/constraintChangeHistory/0/previousAlternatives/0");

        // 模拟目录维护后，历史结果仍解释当时核对过的配置，入口实时隐藏。
        jdbcTemplate.update("""
                UPDATE offer SET gpu_count = 3, configuration = 'updated', entry_status = 'CONFIRMED_INVALID'
                WHERE id = ?
                """, candidate.id());
        jdbcTemplate.update("""
                UPDATE gpu_model SET name = 'updated model' WHERE id = (SELECT gpu_model_id FROM offer WHERE id = ?)
                """, candidate.id());

        JsonNode historical = detail(path).at("/constraintChangeHistory/0/previousAlternatives/0");
        assertThat(historical.path("gpuCount").asInt()).isEqualTo(2);
        assertThat(historical.path("configuration")).isEqualTo(archived.path("configuration"));
        assertThat(historical.path("gpuModelName")).isEqualTo(archived.path("gpuModelName"));
        assertThat(historical.path("unmetConditions")).isEqualTo(original.at("/alternatives/0/unmetConditions"));
        assertThat(historical.path("entryStatus").asText()).isEqualTo("CONFIRMED_INVALID");
        assertThat(historical.has("rentalEntryUrl")).isFalse();
    }

    @Test
    void decimalCostLimitBelowTheCandidateStaysBelowItAfterSaving() throws Exception {
        offer(2, "10");
        JsonNode original = create("""
                {"content":"训练","mustSatisfyConditions":{"gpuCount":2,"maxTotalCost":100},
                 "rentalDurationHours":10,"budgetAmount":250,"currency":"CNY"}
                """);
        String path = requestPath(original);
        HttpResponse<String> response = post(path + "/constraint-changes", """
                {"confirmed":true,"changes":{"maxTotalCost":199.99999999999999999}}
                """, owner);
        assertThat(expect(response, 200).at("/data/status").asText()).isEqualTo("NO_MATCH");
        JsonNode exact = objectMapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .readTree(response.body());
        assertThat(exact.at("/data/mustSatisfyConditions/maxTotalCost").decimalValue())
                .isEqualByComparingTo("199.99999999999999999");
        assertThat(exact.at("/data/alternatives/0/unmetConditions/0/difference").decimalValue())
                .isEqualByComparingTo("0.00000000000000001");
    }

    @Test
    void preservesTheExactValueOfAnOmittedNumericCondition() throws Exception {
        offer(2, "10");
        JsonNode original = create("""
                {"content":"训练","mustSatisfyConditions":{"gpuCount":3},
                 "rentalDurationHours":10,"budgetAmount":250,"currency":"CNY"}
                """);
        String path = requestPath(original);

        expect(post(path + "/constraint-changes", """
                {"confirmed":true,"changes":{"minGpuMemoryGb":24.1234567890123456789}}
                """, owner), 200);
        HttpResponse<String> response = post(path + "/constraint-changes", """
                {"confirmed":true,"changes":{"gpuCount":2}}
                """, owner);
        expect(response, 200);
        JsonNode exact = objectMapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .readTree(response.body());
        assertThat(exact.at("/data/mustSatisfyConditions/minGpuMemoryGb").decimalValue())
                .isEqualByComparingTo("24.1234567890123456789");
        assertThat(exact.at("/data/constraintChangeHistory/1/previousConditions/minGpuMemoryGb").decimalValue())
                .isEqualByComparingTo("24.1234567890123456789");
    }

    @Test
    void clearingAnAnsweredDurationCreatesANewQuestionAndRescreensAfterTheNewAnswer() throws Exception {
        var offer = offer(2, "14");
        JsonNode created = create("""
                {"content":"训练","mustSatisfyConditions":{"gpuCount":2},"budgetAmount":250,"currency":"CNY"}
                """);
        String path = requestPath(created);
        long firstQuestion = created.at("/clarifications/0/questionId").asLong();
        JsonNode original = answer(path, firstQuestion, 10);
        assertThat(original.path("status").asText()).isEqualTo("NO_MATCH");

        JsonNode pending = expect(post(path + "/constraint-changes", """
                {"confirmed":true,"changes":{"rentalDurationHours":null}}
                """, owner), 200).path("data");
        assertThat(pending.path("status").asText()).isEqualTo("PENDING_INPUT");
        assertThat(pending.has("rentalDurationHours")).isFalse();
        assertThat(pending.path("budgetAmount").asInt()).isEqualTo(250);
        assertThat(pending.path("recommendationResults")).isEmpty();
        assertThat(pending.has("noMatchReasons")).isFalse();
        assertThat(pending.has("alternatives")).isFalse();
        assertThat(pending.path("clarifications")).hasSize(1);
        assertThat(pending.at("/clarifications/0/questionKind").asText()).isEqualTo("RENTAL_DURATION");
        long newQuestion = pending.at("/clarifications/0/questionId").asLong();
        assertThat(newQuestion).isPositive().isNotEqualTo(firstQuestion);
        assertThat(pending.at("/constraintChangeHistory/0/previousClarifications/0/answer").asInt()).isEqualTo(10);
        assertThat(pending.at("/constraintChangeHistory/0/previousAlternatives")).isEqualTo(original.path("alternatives"));
        assertThat(detail(path)).isEqualTo(pending);

        expect(post(path + "/answers", """
                {"questionId":%d,"answer":8}
                """.formatted(firstQuestion), owner), 422);
        assertThat(detail(path)).isEqualTo(pending);

        JsonNode matched = answer(path, newQuestion, 8);
        assertThat(matched.path("status").asText()).isEqualTo("MATCHED");
        assertThat(matched.at("/recommendationResults/0/offerId").asLong()).isEqualTo(offer.id());
        assertThat(matched.at("/recommendationResults/0/estimatedTotalCost").asInt()).isEqualTo(224);
        assertThat(detail(path)).isEqualTo(matched);
    }

    @Test
    void unconfirmedOrInvalidChangesLeaveBothConditionsAndResultsUntouched() throws Exception {
        offer(2, "14");
        JsonNode original = create("""
                {"content":"训练","mustSatisfyConditions":{"gpuCount":2,"maxTotalCost":200},
                 "rentalDurationHours":10,"budgetAmount":250,"currency":"CNY"}
                """);
        String path = requestPath(original);
        for (String invalid : List.of(
                "{\"changes\":{\"maxTotalCost\":300}}",
                "{\"confirmed\":false,\"changes\":{\"gpuCount\":2}}",
                "{\"confirmed\":\"true\",\"changes\":{\"gpuCount\":2}}",
                "{\"confirmed\":true,\"changes\":{}}",
                "{\"confirmed\":true,\"changes\":{\"maxTotalCost\":300,\"gpuCount\":0}}",
                "{\"confirmed\":true,\"changes\":{\"unknown\":null}}",
                "{\"confirmed\":true,\"changes\":{\"sortPreferences\":[]}}",
                "{\"confirmed\":true,\"changes\":{\"budgetAmount\":250.001}}",
                "{\"confirmed\":true,\"changes\":{\"gpuCount\":2.0,\"maxTotalCost\":300}}",
                "{\"confirmed\":true,\"changes\":{\"rentalDurationHours\":-1}}",
                "{\"confirmed\":true,\"changes\":{\"gpuCount\":0,\"gpuCount\":2}}")) {
            JsonNode error = expect(post(path + "/constraint-changes", invalid, owner), 422);
            assertThat(error.path("code").asText()).isEqualTo("INVALID_CONDITION");
            assertThat(detail(path)).isEqualTo(original);
        }
    }

    @Test
    void anonymousAndOtherAccountsCannotChangeTheOwnersRequest() throws Exception {
        offer(2, "10");
        accounts.register("constraint-other");
        String other = accounts.login("constraint-other");
        JsonNode original = create("""
                {"content":"训练","mustSatisfyConditions":{"gpuCount":3},
                 "rentalDurationHours":10,"budgetAmount":250,"currency":"CNY"}
                """);
        String path = requestPath(original);
        String body = """
                {"confirmed":true,"changes":{"gpuCount":2}}
                """;
        assertThat(expect(post(path + "/constraint-changes", body, null), 401).path("code").asText())
                .isEqualTo("AUTH_REQUIRED");
        assertThat(expect(post(path + "/constraint-changes", body, other), 404).path("code").asText())
                .isEqualTo("DEMAND_NOT_FOUND");
        assertThat(detail(path)).isEqualTo(original);
    }

    @Test
    void pendingAndMatchedRequestsRejectConfirmedChanges() throws Exception {
        offer(2, "10");
        JsonNode matched = create("""
                {"content":"训练","rentalDurationHours":10,"budgetAmount":250,"currency":"CNY"}
                """);
        JsonNode pending = create("""
                {"content":"训练","budgetAmount":250,"currency":"CNY"}
                """);
        assertThat(matched.path("status").asText()).isEqualTo("MATCHED");
        assertThat(pending.path("status").asText()).isEqualTo("PENDING_INPUT");
        for (JsonNode original : List.of(matched, pending)) {
            String path = requestPath(original);
            JsonNode error = expect(post(path + "/constraint-changes", """
                    {"confirmed":true,"changes":{"gpuCount":2}}
                    """, owner), 409);
            assertThat(error.path("code").asText()).isEqualTo("INVALID_TRANSITION");
            assertThat(detail(path)).isEqualTo(original);
        }
    }

    @Test
    void resultWriteFailureRollsBackTheConfirmedChange() throws Exception {
        offer(2, "10");
        JsonNode original = create("""
                {"content":"训练","mustSatisfyConditions":{"gpuCount":3},
                 "rentalDurationHours":10,"budgetAmount":250,"currency":"CNY"}
                """);
        String path = requestPath(original);
        // 在旧条件已归档后让新结果写入失败，观察整笔事务是否回滚。
        jdbcTemplate.execute("""
                ALTER TABLE recommendation_result ADD CONSTRAINT ck_test_initial_revision CHECK (revision = 0)
                """);
        String change = """
                {"confirmed":true,"changes":{"gpuCount":2}}
                """;
        try {
            expect(post(path + "/constraint-changes", change, owner), 500);
            assertThat(detail(path)).isEqualTo(original);
        } finally {
            jdbcTemplate.execute("ALTER TABLE recommendation_result DROP CONSTRAINT ck_test_initial_revision");
        }

        JsonNode retried = expect(post(path + "/constraint-changes", change, owner), 200).path("data");
        assertThat(retried.path("status").asText()).isEqualTo("MATCHED");
        assertThat(retried.path("constraintChangeHistory")).hasSize(1);
    }

    @Test
    void concurrentConfirmationChecksTheLatestStateUnderTheRequestLock() throws Exception {
        offer(2, "10");
        JsonNode original = create("""
                {"content":"训练","mustSatisfyConditions":{"gpuCount":3},
                 "rentalDurationHours":10,"budgetAmount":250,"currency":"CNY"}
                """);
        String path = requestPath(original);
        HttpRequest change = request(path + "/constraint-changes", owner).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"confirmed":true,"changes":{"gpuCount":2}}
                        """)).build();

        var first = client.sendAsync(change, HttpResponse.BodyHandlers.ofString());
        var second = client.sendAsync(change, HttpResponse.BodyHandlers.ofString());
        assertThat(List.of(first.get(10, TimeUnit.SECONDS).statusCode(), second.get(10, TimeUnit.SECONDS).statusCode()))
                .containsExactlyInAnyOrder(200, 409);
        JsonNode current = detail(path);
        assertThat(current.path("status").asText()).isEqualTo("MATCHED");
        assertThat(current.path("constraintChangeHistory")).hasSize(1);
    }

    private JsonNode answer(String path, long questionId, int hours) throws Exception {
        return expect(post(path + "/answers", """
                {"questionId":%d,"answer":%d}
                """.formatted(questionId, hours), owner), 200).path("data");
    }

    private RecommendationFixtures.OfferRow offer(int cards, String unitPrice) {
        return fixtures.insertOffer(cards, unitPrice, null, "0", "CNY", fixtures.validQuote(), "CONFIRMED_AVAILABLE");
    }

    private JsonNode create(String body) throws Exception {
        return expect(post(PATH, body, owner), 201).path("data");
    }

    private String requestPath(JsonNode data) {
        return PATH + "/" + data.path("requestId").asLong();
    }

    private JsonNode detail(String path) throws Exception {
        return expect(client.send(request(path, owner).GET().build(), HttpResponse.BodyHandlers.ofString()), 200)
                .path("data");
    }

    private HttpResponse<String> post(String path, String body, String cookie) throws Exception {
        return client.send(request(path, cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path, String cookie) {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (cookie != null) {
            builder.header("Cookie", "JSESSIONID=" + cookie);
        }
        return builder;
    }

    private JsonNode expect(HttpResponse<String> response, int status) throws Exception {
        assertThat(response.statusCode()).as("响应正文 %s", response.body()).isEqualTo(status);
        return objectMapper.readTree(response.body());
    }
}
