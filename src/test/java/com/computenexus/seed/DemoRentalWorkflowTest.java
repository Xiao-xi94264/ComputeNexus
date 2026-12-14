package com.computenexus.seed;

import com.computenexus.common.ClockProvider;
import com.computenexus.service.FoundationSeedService;
import com.computenexus.service.QuoteCollectionResult;
import com.computenexus.service.QuoteCollectionService;
import com.computenexus.service.RunpodH100Collector;
import com.computenexus.support.AccountSessionFixture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:demo-workflow;MODE=MySQL")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class DemoRentalWorkflowTest {

    private static final String MODEL = "NVIDIA H100 SXM 80 GB";
    private static final String RUNPOD = "https://www.runpod.io/pricing";
    private static final String RUNPOD_ENTRY = "https://console.runpod.io/deploy?gpu=H100+SXM";
    private static final String LAMBDA = "https://lambda.com/pricing";
    private static final String CSV_HEADER = "platformId,gpuModelId,gpuCount,configuration,offerSourceUrl,"
            + "rentalEntryUrl,quoteSourceUrl,verifiedAt,currency,billingMode,unitPrice,fixedFee,billingQuantity,mandatoryFee";
    private static final String LOCAL_SOURCE = "https://first.example/quote";
    private static final String LOCAL_ENTRY = "https://first.example/rent";
    private static final String RECEIPT = "https://receipts.example/simulated-business-data/demo-rental";

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate db;
    @Autowired
    private FoundationSeedService seed;
    @Autowired
    private QuoteCollectionService collection;
    @Autowired
    private ClockProvider clockProvider;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private String admin;

    @BeforeEach
    void loginAsSeedAdmin() throws Exception {
        seed.load(SeedFixtures.DEMO_PASSWORD);
        admin = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
    }

    @Test
    void runsRentalWorkflowWithIndependentLocalData() throws Exception {
        Instant verifiedAt = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
        long model = gpuModel("https://gpu.example/h100");
        long firstPlatform = platform("本地测试平台一", LOCAL_SOURCE);
        long secondPlatform = platform("本地测试平台二", "https://second.example/quote");
        long first = createOffer(firstPlatform, model, LOCAL_SOURCE, LOCAL_ENTRY);
        var run = collection.collect(target -> new QuoteCollectionResult(target.offerId(), LOCAL_SOURCE,
                verifiedAt, "USD", "PER_GPU_HOUR", new BigDecimal("4.00"), null, null, BigDecimal.ZERO), first);
        assertCollected(first, run.collectionRunId(), "本地测试平台一", LOCAL_SOURCE, verifiedAt, "4.00");

        long second = importOffers(csvRow(secondPlatform, model, "本地测试配置", "https://second.example/quote",
                "https://second.example/rent", verifiedAt, "5.00", "0")).get(0).path("offerId").asLong();
        JsonNode comparison = compare(second, first);
        JsonNode ranking = comparison.path("priceRankings");
        assertThat(ranking).hasSize(1);
        assertThat(ranking.get(0).path("entries")).hasSize(2);
        assertThat(ranking.get(0).path("entries").get(0).path("offerId").asLong()).isEqualTo(first);
        money(ranking.get(0).path("entries").get(0), "estimatedTotalCost", "40.00");
        money(ranking.get(0).path("entries").get(1), "estimatedTotalCost", "50.00");

        data(send("PUT", "/admin/offers/" + first + "/entry-status", admin,
                Map.of("entryStatus", "CONFIRMED_AVAILABLE", "sourceUrl", LOCAL_SOURCE)), 200);
        data(send("PUT", "/admin/offers/" + second + "/entry-status", admin,
                Map.of("entryStatus", "CONFIRMED_AVAILABLE", "sourceUrl", "https://second.example/quote")), 200);
        verifyBusinessWorkflow(first, verifiedAt);
    }

    @Test
    void replaysVerifiedCsvWithoutExternalCalls() throws Exception {
        JsonNode imported = importVerifiedBackup();
        assertBackupQuote(imported.get(0).path("offerId").asLong(), RUNPOD, "4.39");
        assertBackupQuote(imported.get(1).path("offerId").asLong(), LAMBDA, "4.89");
    }

    private void assertBackupQuote(long offer, String source, String rate) throws Exception {
        JsonNode quote = get("/offers/" + offer + "/quotes", null).path("items").get(0);
        assertThat(quote.path("sourceUrl").asText()).isEqualTo(source);
        assertThat(quote.path("verifiedAt").asText()).isEqualTo("2026-12-14T10:48:44Z");
        money(quote, "unitPrice", rate);
    }

    private JsonNode importVerifiedBackup() throws Exception {
        assertThat(gpuModel("https://www.nvidia.com/en-us/data-center/h100/")).isEqualTo(1);
        assertThat(platform("Runpod", RUNPOD)).isEqualTo(1);
        assertThat(platform("Lambda", LAMBDA)).isEqualTo(2);
        var resource = new ClassPathResource("team-rental-history-06/verified-quotes.csv");
        JsonNode imported = importCsv(resource.getContentAsString(StandardCharsets.UTF_8));
        assertThat(imported).hasSize(2);
        return imported;
    }

    @Test
    @EnabledIfSystemProperty(named = "computenexus.demo.live", matches = "true")
    void comparesRealPublicQuotesAndTracesRunpodCollection() throws Exception {
        JsonNode imported = importVerifiedBackup();
        long runpod = imported.get(0).path("offerId").asLong();
        long lambda = imported.get(1).path("offerId").asLong();
        String lambdaVerifiedAt = get("/offers/" + lambda + "/quotes", null).path("items").get(0)
                .path("verifiedAt").asText();

        var outcome = collection.collect(new RunpodH100Collector(json, clockProvider), runpod);
        Instant verifiedAt = outcome.quote().getVerifiedAt();
        String rate = outcome.quote().getUnitPrice().toPlainString();
        assertCollected(runpod, outcome.collectionRunId(), "Runpod", RUNPOD, verifiedAt, rate);

        data(send("PUT", "/admin/offers/" + runpod + "/entry-status", admin,
                Map.of("entryStatus", "CONFIRMED_AVAILABLE", "sourceUrl", RUNPOD)), 200);
        assertRedirect(runpod, null, RUNPOD_ENTRY);

        JsonNode comparison = compare(runpod, lambda);
        JsonNode offers = comparison.path("offers");
        assertThat(offers).hasSize(2);
        assertPublicComputeCost(offers.get(0), "Runpod", rate, verifiedAt.toString());
        assertPublicComputeCost(offers.get(1), "Lambda", "4.89", lambdaVerifiedAt);
        assertThat(comparison.path("priceRankings").isArray()).isTrue();
        assertThat(comparison.path("priceRankings")).isEmpty();
        System.out.printf("Runpod collectionRunId=%d offerId=%d quoteId=%d verifiedAt=%s rate=%s; "
                        + "Lambda offerId=%d verifiedAt=%s%n", outcome.collectionRunId(), runpod,
                outcome.quote().getId(), verifiedAt, rate, lambda, lambdaVerifiedAt);
    }

    private void verifyBusinessWorkflow(long offer, Instant verifiedAt) throws Exception {
        String owner = login(FoundationSeedService.DEMO_OWNER_USERNAME);
        String member = login(FoundationSeedService.DEMO_UNJOINED_USERNAME);
        String colleague = login(FoundationSeedService.DEMO_MEMBER_USERNAME);
        long teamId = db.queryForObject("SELECT id FROM team WHERE name = ?", Long.class,
                FoundationSeedService.DEMO_TEAM_NAME);
        long projectId = db.queryForObject("SELECT id FROM project WHERE team_id = ? AND name = ?", Long.class,
                teamId, FoundationSeedService.DEMO_PROJECT_NAMES.get(1));
        String team = "/teams/" + teamId;
        data(send("PUT", team + "/budget", owner, Map.of("totalBudget", 200, "currency", "USD")), 200);
        data(send("PUT", team + "/projects/" + projectId + "/budget", owner, Map.of("projectLimit", 200)), 200);

        JsonNode added = post(team + "/members", owner,
                Map.of("username", FoundationSeedService.DEMO_UNJOINED_USERNAME), 201);
        assertThat(added.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(added.path("username").asText()).isEqualTo(FoundationSeedService.DEMO_UNJOINED_USERNAME);

        JsonNode selection = post("/recommendation-requests", member, Map.of("content", "单卡 H100 演示选型",
                "rentalDurationHours", 10, "budgetAmount", 100, "currency", "USD",
                "mustSatisfyConditions", Map.of("gpuCount", 1),
                "sortPreferences", List.of(Map.of("type", "LOWEST_TOTAL_COST"))), 201);
        assertThat(selection.path("status").asText()).isEqualTo("MATCHED");
        assertThat(selection.path("recommendationResults")).hasSize(2);
        long selected = selection.path("recommendationResults").get(0).path("offerId").asLong();
        assertThat(selected).isEqualTo(offer);
        long application = submit(team, member, projectId, selected);
        String applicationPath = "/applications/" + application;
        JsonNode approval = post(applicationPath + "/decisions", owner, Map.of("action", "APPROVE"), 200);
        assertThat(approval.path("application").path("status").asText()).isEqualTo("APPROVED");
        money(approval, "approvedAmount", "100");
        String approvalOperation = approval.path("approvalRecord").path("operationNumber").asText();

        assertRedirect(selected, member, LOCAL_ENTRY);
        JsonNode expense = post(applicationPath + "/expense", member, Map.of(
                "items", List.of(Map.of("name", "模拟业务数据：算力费用", "amount", "75")),
                "evidences", List.of(Map.of("evidenceUrl", RECEIPT))), 201);
        assertThat(expense.path("simulatedBusinessData").asBoolean()).isTrue();
        long expenseId = expense.path("expenseId").asLong();
        String settlementOperation = "demo-rental-06-settle";
        JsonNode confirmation = post("/expenses/" + expenseId + "/confirmation", owner,
                Map.of("operationNumber", settlementOperation), 200);
        money(confirmation, "confirmedAmount", "75");
        money(confirmation, "releasedAmount", "25");

        String newerSource = "https://first.example/quote-updated";
        Instant newerVerification = verifiedAt.plusSeconds(30);
        post("/admin/offers/" + selected + "/quotes", admin, Map.of("sourceUrl", newerSource,
                "verifiedAt", newerVerification.toString(), "currency", "USD", "billingMode", "PER_GPU_HOUR",
                "unitPrice", 6, "mandatoryFee", 0), 201);

        String history = team + "/rental-history";
        JsonNode detail = get(history + "/" + application, owner);
        assertThat(detail.path("status").asText()).isEqualTo("SETTLED");
        assertThat(detail.path("simulatedBusinessData").asBoolean()).isTrue();
        money(detail, "approvedAmount", "100");
        assertAmountsAndEvidence(detail.path("expense"));
        assertThat(detail.path("expense").path("operationNumber").asText()).isEqualTo(settlementOperation);
        assertThat(detail.path("snapshot").path("sourceUrl").asText()).isEqualTo(LOCAL_SOURCE);
        assertThat(detail.path("snapshot").path("verifiedAt").asText()).isEqualTo(verifiedAt.toString());
        JsonNode transactions = detail.path("budgetTransactions");
        assertThat(transactions).hasSize(4);
        assertTransactions(transactions, "OCCUPY", approvalOperation, application, null, "0", "100");
        assertTransactions(transactions, "SETTLE", settlementOperation, application, expenseId, "100", "0");

        long otherApplication = submit(team, colleague, projectId, selected);
        assertThat(get(history, owner).path("items")).hasSize(2);
        JsonNode memberPage = get(history, member).path("items");
        assertThat(memberPage).hasSize(1);
        assertThat(memberPage.get(0).path("applicationId").asLong()).isEqualTo(application);
        assertThat(memberPage.get(0).has("budgetTransactions")).isFalse();
        JsonNode memberDetail = get(history + "/" + application, member);
        assertAmountsAndEvidence(memberDetail.path("expense"));
        assertThat(memberDetail.has("budgetTransactions")).isFalse();
        var forbidden = send("GET", history + "/" + otherApplication, member, null);
        assertThat(forbidden.statusCode()).isEqualTo(404);
        assertThat(json.readTree(forbidden.body()).path("code").asText()).isEqualTo("RENTAL_RECORD_NOT_FOUND");
    }

    private void assertAmountsAndEvidence(JsonNode expense) {
        money(expense, "confirmedAmount", "75");
        money(expense, "currentAmount", "75");
        money(expense, "releasedAmount", "25");
        assertThat(expense.path("evidences").get(0).path("evidenceUrl").asText()).isEqualTo(RECEIPT);
    }

    private void assertRedirect(long offer, String session, String entry) throws Exception {
        var redirect = send("GET", "/offers/" + offer + "/rental-entry", session, null);
        assertThat(redirect.statusCode()).isEqualTo(302);
        assertThat(redirect.headers().firstValue("Location")).contains(entry);
    }

    private void assertTransactions(JsonNode transactions, String changeType, String operation, long application,
                                    Long expense, String before, String after) {
        assertThat(operation).isNotBlank();
        var matching = StreamSupport.stream(transactions.spliterator(), false)
                .filter(row -> row.path("changeType").asText().equals(changeType)).toList();
        assertThat(matching).extracting(row -> row.path("budgetObject").asText())
                .containsExactlyInAnyOrder("TEAM", "PROJECT");
        assertThat(matching).allSatisfy(row -> {
            assertThat(row.path("transactionId").asLong()).isPositive();
            assertThat(row.path("computeApplicationId").asLong()).isEqualTo(application);
            assertThat(row.path("operationNumber").asText()).isEqualTo(operation);
            if (expense != null) {
                assertThat(row.path("expenseId").asLong()).isEqualTo(expense);
            } else {
                assertThat(row.has("expenseId")).isFalse();
            }
            money(row, "amountBefore", before);
            money(row, "amountAfter", after);
        });
    }

    private void assertPublicComputeCost(JsonNode offer, String platform, String rate, String verifiedAt) {
        assertThat(offer.path("platformName").asText()).isEqualTo(platform);
        assertThat(offer.path("gpuModelName").asText()).isEqualTo(MODEL);
        assertThat(offer.path("gpuCount").asInt()).isEqualTo(1);
        JsonNode cost = offer.path("cost");
        assertThat(cost.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(cost.path("currency").asText()).isEqualTo("USD");
        assertThat(cost.path("verifiedAt").asText()).isEqualTo(verifiedAt);
        assertThat(cost.path("pendingItems").get(0).asText()).isEqualTo("必收项");
        money(cost, "knownCost", new BigDecimal(rate).multiply(BigDecimal.TEN).toPlainString());
        assertThat(cost.has("estimatedTotalCost")).isFalse();
    }

    private void assertCollected(long offer, long runId, String platform, String source, Instant verifiedAt,
                                 String rate) throws Exception {
        assertThat(runId).isPositive();
        JsonNode run = get("/admin/collection-runs", admin).path("items").get(0);
        assertThat(run.path("collectionRunId").asLong()).isEqualTo(runId);
        assertThat(run.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(Instant.parse(run.path("recordedAt").asText())).isAfterOrEqualTo(verifiedAt);
        assertThat(run.path("offerId").asLong()).isEqualTo(offer);
        assertThat(run.path("platformName").asText()).isEqualTo(platform);
        JsonNode quote = get("/offers/" + offer + "/quotes", null).path("items").get(0);
        assertThat(quote.path("sourceUrl").asText()).isEqualTo(source);
        assertThat(quote.path("verifiedAt").asText()).isEqualTo(verifiedAt.toString());
        money(quote, "unitPrice", rate);
    }

    private JsonNode compare(long first, long second) throws Exception {
        return post("/offer-comparisons", null, Map.of("offerIds", List.of(first, second), "durationHours", 10), 200);
    }

    private long submit(String team, String member, long project, long offer) throws Exception {
        JsonNode application = post(team + "/applications", member,
                Map.of("projectId", project, "offerId", offer, "requestedAmount", 100, "rentalDurationHours", 10),
                201);
        assertThat(application.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        return application.path("applicationId").asLong();
    }

    private long createOffer(long platform, long gpu, String source, String entry) throws Exception {
        return post("/admin/offers", admin, Map.of("platformId", platform, "gpuModelId", gpu, "gpuCount", 1,
                "configuration", "本地测试配置", "sourceUrl", source, "rentalEntryUrl", entry), 201)
                .path("offerId").asLong();
    }

    private long gpuModel(String source) throws Exception {
        return post("/admin/gpu-models", admin, Map.of("name", MODEL, "parameters", "80 GB", "sourceUrl", source),
                201).path("gpuModelId").asLong();
    }

    private long platform(String name, String source) throws Exception {
        return post("/admin/platforms", admin, Map.of("name", name, "sourceUrl", source), 201)
                .path("platformId").asLong();
    }

    private String csvRow(long platform, long gpu, String config, String source, String entry, Instant verified,
                          String rate, String mandatoryFee) {
        return String.join(",", Long.toString(platform), Long.toString(gpu), "1", config, source, entry, source,
                verified.toString(), "USD", "PER_GPU_HOUR", rate, "", "", mandatoryFee);
    }

    private JsonNode importOffers(String row) throws Exception {
        return importCsv(CSV_HEADER + "\n" + row + "\n");
    }

    private JsonNode importCsv(String csv) throws Exception {
        var request = request("/admin/offer-imports", admin).header("Content-Type", "text/csv; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(csv)).build();
        JsonNode items = data(http.send(request, HttpResponse.BodyHandlers.ofString()), 200).path("items");
        assertThat(items).isNotEmpty().allSatisfy(item -> {
            assertThat(item.path("status").asText()).isEqualTo("REGISTERED");
            assertThat(item.path("offerId").asLong()).isPositive();
        });
        return items;
    }

    private String login(String username) throws Exception {
        var response = send("POST", "/auth/login", null,
                Map.of("username", username, "password", SeedFixtures.DEMO_PASSWORD));
        assertThat(response.statusCode()).isEqualTo(200);
        String session = AccountSessionFixture.sessionIdOf(response);
        assertThat(session != null && !session.isBlank()).as("会话已签发").isTrue();
        return session;
    }

    private JsonNode get(String path, String session) throws Exception {
        return data(send("GET", path, session, null), 200);
    }

    private JsonNode post(String path, String session, Map<String, ?> body, int status) throws Exception {
        return data(send("POST", path, session, body), status);
    }

    private HttpRequest.Builder request(String path, String session) {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path));
        if (session != null) {
            request.header("Cookie", "JSESSIONID=" + session);
        }
        return request;
    }

    private HttpResponse<String> send(String method, String path, String session, Map<String, ?> body) throws Exception {
        var request = request(path, session);
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
        }
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return response;
    }

    private JsonNode data(HttpResponse<String> response, int status) throws Exception {
        JsonNode body = json.readTree(response.body());
        assertThat(response.statusCode()).as("%s %s %s",
                response.request().method(), response.uri().getPath(), body.path("code").asText()).isEqualTo(status);
        assertThat(body.path("code").asText()).isEqualTo("0");
        return body.path("data");
    }

    private void money(JsonNode node, String name, String expected) {
        assertThat(node.path(name).isNumber()).as(name).isTrue();
        assertThat(node.path(name).decimalValue()).as(name).isEqualByComparingTo(expected);
    }
}
