package com.computenexus.seed;

import com.computenexus.common.ClockProvider;
import com.computenexus.service.FoundationSeedService;
import com.computenexus.service.GpushareCollector;
import com.computenexus.service.QuoteCollectionResult;
import com.computenexus.service.QuoteCollectionService;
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

    private static final String MODEL = "NVIDIA RTX 3090 24 GB";
    /** AutoDL 官网：面向中国大陆、按小时以人民币计价的 GPU 租用平台。 */
    private static final String AUTODL = "https://www.autodl.com/";
    private static final String AUTODL_ENTRY = "https://www.autodl.com/market/list";
    /** 恒源云（GPUSHARE）官网：面向中国大陆、按小时以人民币计价的 GPU 租用平台。 */
    private static final String GPUSHARE = "https://gpushare.com/";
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

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private String admin;

    @BeforeEach
    void loginAsSeedAdmin() throws Exception {
        seed.load(SeedFixtures.DEMO_PASSWORD);
        admin = login(FoundationSeedService.DEMO_ADMIN_USERNAME);
    }

    @Test
    void runsRentalWorkflowWithIndependentLocalData() throws Exception {
        assertThat(get("/offers", null).path("items")).isEmpty();
        Instant verifiedAt = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
        long model = gpuModel("https://gpu.example/h100");
        long firstPlatform = platform("本地测试平台一", LOCAL_SOURCE);
        long secondPlatform = platform("本地测试平台二", "https://second.example/quote");
        long first = createOffer(firstPlatform, model, LOCAL_SOURCE, LOCAL_ENTRY);
        var run = collection.collect(target -> new QuoteCollectionResult(target.offerId(), LOCAL_SOURCE,
                verifiedAt, "CNY", "PER_GPU_HOUR", new BigDecimal("4.00"), null, null, BigDecimal.ZERO), first);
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
        JsonNode list = get("/offers", null);
        assertThat(list.path("totalItems").asLong()).isEqualTo(2);
        JsonNode detail = get("/offers/" + first, null);
        assertThat(detail.path("sourceUrl").asText()).isEqualTo(LOCAL_SOURCE);
        assertThat(detail.path("rentalEntryUrl").asText()).isEqualTo(LOCAL_ENTRY);

        long incomplete = createOffer(firstPlatform, model, LOCAL_SOURCE + "-incomplete", LOCAL_ENTRY);
        Map<String, Object> quote = Map.of("sourceUrl", LOCAL_SOURCE + "-quote", "verifiedAt", verifiedAt.toString(),
                "currency", "HKD", "billingMode", "PER_GPU_HOUR", "unitPrice", 3);
        var invalid = send("POST", "/admin/offers/" + incomplete + "/quotes", admin, quote);
        assertThat(invalid.statusCode()).isEqualTo(422);
        assertThat(json.readTree(invalid.body()).path("code").asText()).isEqualTo("INVALID_QUOTE");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> collection.collect(
                target -> new QuoteCollectionResult(target.offerId(), LOCAL_SOURCE, verifiedAt, "HKD",
                        "PER_GPU_HOUR", new BigDecimal("3"), null, null, null), incomplete))
                .isInstanceOfSatisfying(com.computenexus.common.BizException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(com.computenexus.common.ErrorCode.INVALID_QUOTE));
        var cnyQuote = new java.util.HashMap<>(quote);
        cnyQuote.put("currency", " cny ");
        post("/admin/offers/" + incomplete + "/quotes", admin, cnyQuote, 201);
        data(send("PUT", "/admin/offers/" + incomplete + "/entry-status", admin,
                Map.of("entryStatus", "CONFIRMED_AVAILABLE", "sourceUrl", LOCAL_SOURCE)), 200);
        JsonNode incompleteComparison = post("/offer-comparisons", null,
                Map.of("offerIds", List.of(incomplete, first), "durationHours", 10,
                        "budgetAmount", 100, "budgetCurrency", "CNY"), 200);
        JsonNode incompleteOffer = incompleteComparison.path("offers").get(0);
        assertThat(incompleteOffer.path("rentalEntryUrl").asText()).isEqualTo(LOCAL_ENTRY);
        assertThat(incompleteOffer.path("cost").path("pendingItems").get(0).asText()).isEqualTo("必收项");
        assertThat(incompleteOffer.has("withinBudget")).isFalse();
        money(incompleteOffer.path("cost"), "knownCost", "30");
        assertThat(incompleteComparison.path("priceRankings").get(0).path("entries")).hasSize(1);
        verifyBusinessWorkflow(first, verifiedAt);
    }

    @Test
    void keepsLegacyNonCnyOffersOutOfPublicUseAndRetainsAdminHistory() throws Exception {
        long model = gpuModel("https://gpu.example/rtx3090");
        long autodl = post("/admin/platforms", admin, Map.of("name", "AutoDL", "sourceUrl", AUTODL), 201)
                .path("platformId").asLong();
        post("/admin/platforms", admin, Map.of("name", "恒源云", "sourceUrl", GPUSHARE), 201);
        var resource = new ClassPathResource("team-rental-history-06/verified-quotes.csv");
        assertThat(importCsv(resource.getContentAsString(StandardCharsets.UTF_8))).hasSize(2).allSatisfy(row -> {
            assertThat(row.path("status").asText()).isEqualTo("REJECTED");
            assertThat(row.path("errorCode").asText()).isEqualTo("INVALID_QUOTE");
        });
        assertThat(db.queryForObject("SELECT COUNT(*) FROM offer", Long.class)).isZero();

        long offer = createOffer(autodl, model, AUTODL, AUTODL_ENTRY);
        Instant verifiedAt = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
        // 历史遗留的非人民币报价：新登记只接受人民币，此处直接落库以核对读取侧的排除。
        db.update("""
                INSERT INTO reference_quote (offer_id, source_url, currency, billing_mode, unit_price,
                                             mandatory_fee, verified_at, expires_at)
                VALUES (?, ?, 'HKD', 'PER_GPU_HOUR', 1.32, 0, ?, ?)
                """, offer, AUTODL, java.sql.Timestamp.from(verifiedAt),
                java.sql.Timestamp.from(verifiedAt.plusSeconds(3600)));
        data(send("PUT", "/admin/offers/" + offer + "/entry-status", admin,
                Map.of("entryStatus", "CONFIRMED_AVAILABLE", "sourceUrl", AUTODL)), 200);
        assertThat(get("/offers", null).path("totalItems").asLong()).isZero();
        for (String suffix : List.of("", "/quotes", "/rental-entry")) {
            assertThat(send("GET", "/offers/" + offer + suffix, null, null).statusCode()).isEqualTo(404);
        }

        String member = login(FoundationSeedService.DEMO_MEMBER_USERNAME);
        assertThat(send("GET", "/admin/offers/" + offer + "/quotes", member, null).statusCode()).isEqualTo(403);
        JsonNode oldQuote = get("/admin/offers/" + offer + "/quotes", admin).path("items").get(0);
        assertThat(oldQuote.path("currency").asText()).isEqualTo("HKD");
        assertThat(oldQuote.path("sourceUrl").asText()).isEqualTo(AUTODL);
        money(oldQuote, "unitPrice", "1.32");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> collection.collect(target -> {
            throw new AssertionError("未核验平台不应实际采集");
        }, offer)).isInstanceOf(com.computenexus.common.BizException.class);
        assertThat(get("/admin/collection-runs", admin).path("items")).isEmpty();
    }

    @Test
    void publishesAndWithdrawsOnlyExplicitlyVerifiedMainlandPlatforms() throws Exception {
        long model = gpuModel("https://gpu.example/h100");
        long platform = post("/admin/platforms", admin, Map.of("name", "待核验模拟平台", "sourceUrl", LOCAL_SOURCE),
                201).path("platformId").asLong();
        long offer = createOffer(platform, model, LOCAL_SOURCE, LOCAL_ENTRY);
        Instant verifiedAt = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
        post("/admin/offers/" + offer + "/quotes", admin, Map.of("sourceUrl", LOCAL_SOURCE,
                "verifiedAt", verifiedAt.toString(), "currency", "CNY", "billingMode", "PER_GPU_HOUR",
                "unitPrice", 4, "mandatoryFee", 0), 201);
        data(send("PUT", "/admin/offers/" + offer + "/entry-status", admin,
                Map.of("entryStatus", "CONFIRMED_AVAILABLE", "sourceUrl", LOCAL_SOURCE)), 200);

        String member = login(FoundationSeedService.DEMO_MEMBER_USERNAME);
        var selection = Map.of("content", "单卡演示", "rentalDurationHours", 10, "budgetAmount", 100,
                "currency", "CNY");
        assertThat(post("/recommendation-requests", member, selection, 201).path("status").asText())
                .isEqualTo("NO_MATCH");
        String review = "/admin/platforms/" + platform + "/mainland-china-status";
        assertThat(send("PUT", review, member, Map.of("mainlandChinaVerified", true)).statusCode()).isEqualTo(403);
        assertThat(get("/offers", null).path("totalItems").asLong()).isZero();

        assertThat(data(send("PUT", review, admin, Map.of("mainlandChinaVerified", true)), 200)
                .path("mainlandChinaVerified").asBoolean()).isTrue();
        data(send("PUT", "/admin/platforms/" + platform + "/quote-window", admin,
                Map.of("quoteValidityHours", 48)), 200);
        assertRedirect(offer, member, LOCAL_ENTRY);
        JsonNode matched = post("/recommendation-requests", member, selection, 201);
        JsonNode result = matched.path("recommendationResults").get(0);
        assertThat(result.path("offerId").asLong()).isEqualTo(offer);
        assertThat(result.path("rentalEntryUrl").asText()).isEqualTo(LOCAL_ENTRY);

        data(send("PUT", review, admin, Map.of("mainlandChinaVerified", false)), 200);
        assertThat(get("/offers", null).path("totalItems").asLong()).isZero();
        JsonNode saved = get("/recommendation-requests/" + matched.path("requestId").asLong(), member)
                .path("recommendationResults").get(0);
        assertThat(saved.path("currency").asText()).isEqualTo("CNY");
        assertThat(saved.has("rentalEntryUrl")).isFalse();
    }

    /**
     * 国内平台实网验收（ADR 0027、0028）：默认跳过，用 {@code -Dcomputenexus.live=true} 启用。
     *
     * <p>覆盖三件事：恒源云自动采集可从官方价格表读取人民币挂牌价并留下可回查的采集记录；
     * 两家国内平台同型号同卡数的人民币方案可完整估算并排名；批准 100、官方入口 302、
     * 登记并确认 75、释放 25 与租借记录详情回查的主链路成立。
     */
    @Test
    @EnabledIfSystemProperty(named = "computenexus.live", matches = "true")
    void verifiesDomesticPlatformsLive() throws Exception {
        long model = gpuModel("https://gpushare.com/docs/getting-started/car/");
        long autodl = platform("AutoDL", AUTODL);
        long gpushare = platform("恒源云", GPUSHARE);
        long autodlOffer = createOffer(autodl, model, AUTODL, AUTODL_ENTRY);
        long gpushareOffer = createOffer(gpushare, model, GPUSHARE, "https://gpushare.com/store");

        // 1) 自动采集：适配器读取恒源云官方价格表，采集记录与报价都可回查。
        var outcome = collection.collect(new GpushareCollector(new ClockProvider()), gpushareOffer);
        assertThat(outcome.collectionRunId()).isPositive();
        JsonNode run = get("/admin/collection-runs", admin).path("items").get(0);
        assertThat(run.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(run.path("platformName").asText()).isEqualTo("恒源云");
        JsonNode collected = get("/offers/" + gpushareOffer + "/quotes", null).path("items").get(0);
        assertThat(collected.path("currency").asText()).isEqualTo("CNY");
        assertThat(collected.path("sourceUrl").asText()).isEqualTo(
                "https://gpushare.com/docs/getting-started/car/");
        assertThat(collected.path("unitPrice").decimalValue()).isGreaterThan(BigDecimal.ZERO);

        // 2) 补齐必收项后的完整报价：AutoDL 另计系统盘 0.10 元/日，恒源云实例自带 20GB 不另计。
        Instant verifiedAt = Instant.now().plusSeconds(1).truncatedTo(ChronoUnit.SECONDS);
        post("/admin/offers/" + autodlOffer + "/quotes", admin, Map.of(
                "sourceUrl", "https://www.autodl.com/docs/price/", "verifiedAt", verifiedAt.toString(),
                "currency", "CNY", "billingMode", "PER_GPU_HOUR", "unitPrice", new BigDecimal("1.32"),
                "fixedFee", BigDecimal.ZERO, "mandatoryFee", new BigDecimal("0.10")), 201);
        post("/admin/offers/" + gpushareOffer + "/quotes", admin, Map.of(
                "sourceUrl", "https://gpushare.com/docs/product/price/", "verifiedAt", verifiedAt.toString(),
                "currency", "CNY", "billingMode", "PER_GPU_HOUR", "unitPrice", new BigDecimal("1.71"),
                "fixedFee", BigDecimal.ZERO, "mandatoryFee", BigDecimal.ZERO), 201);
        data(send("PUT", "/admin/offers/" + autodlOffer + "/entry-status", admin,
                Map.of("entryStatus", "CONFIRMED_AVAILABLE", "sourceUrl", AUTODL)), 200);
        data(send("PUT", "/admin/offers/" + gpushareOffer + "/entry-status", admin,
                Map.of("entryStatus", "CONFIRMED_AVAILABLE", "sourceUrl", GPUSHARE)), 200);

        // 3) 10 小时比价：两家同型号同卡数的人民币方案都完整可估算并参与排名。
        JsonNode ranking = compare(autodlOffer, gpushareOffer).path("priceRankings").get(0);
        assertThat(ranking.path("entries")).hasSize(2);
        assertThat(ranking.path("entries").get(0).path("offerId").asLong()).isEqualTo(autodlOffer);
        money(ranking.path("entries").get(0), "estimatedTotalCost", "13.30");
        money(ranking.path("entries").get(1), "estimatedTotalCost", "17.10");

        // 4) 主链路：直接添加成员、申请 100、批准、官方入口 302、登记并确认 75、释放 25。
        String owner = login(FoundationSeedService.DEMO_OWNER_USERNAME);
        String member = login(FoundationSeedService.DEMO_UNJOINED_USERNAME);
        long teamId = db.queryForObject("SELECT id FROM team WHERE name = ?", Long.class,
                FoundationSeedService.DEMO_TEAM_NAME);
        long projectId = db.queryForObject("SELECT id FROM project WHERE team_id = ? AND name = ?", Long.class,
                teamId, FoundationSeedService.DEMO_PROJECT_NAMES.get(1));
        String team = "/teams/" + teamId;
        data(send("PUT", team + "/budget", owner, Map.of("totalBudget", 200, "currency", "CNY")), 200);
        data(send("PUT", team + "/projects/" + projectId + "/budget", owner, Map.of("projectLimit", 200)), 200);
        post(team + "/members", owner, Map.of("username", FoundationSeedService.DEMO_UNJOINED_USERNAME), 201);

        long application = submit(team, member, projectId, autodlOffer);
        JsonNode approval = post("/applications/" + application + "/decisions", owner,
                Map.of("action", "APPROVE"), 200);
        money(approval, "approvedAmount", "100");
        assertRedirect(autodlOffer, member, AUTODL_ENTRY);

        JsonNode expense = post("/applications/" + application + "/expense", member, Map.of(
                "items", List.of(Map.of("name", "模拟业务数据：算力费用", "amount", "75")),
                "evidences", List.of(Map.of("evidenceUrl", RECEIPT))), 201);
        long expenseId = expense.path("expenseId").asLong();
        JsonNode confirmation = post("/expenses/" + expenseId + "/confirmation", owner,
                Map.of("operationNumber", "live-06-settle"), 200);
        money(confirmation, "confirmedAmount", "75");
        money(confirmation, "releasedAmount", "25");

        // 5) 一次详情查询回查批准 100、确认 75、释放 25 与四条预算流水。
        JsonNode detail = get(team + "/rental-history/" + application, owner);
        assertThat(detail.path("status").asText()).isEqualTo("SETTLED");
        assertThat(detail.path("currency").asText()).isEqualTo("CNY");
        assertThat(detail.path("simulatedBusinessData").asBoolean()).isTrue();
        money(detail, "approvedAmount", "100");
        assertAmountsAndEvidence(detail.path("expense"));
        assertThat(detail.path("budgetTransactions")).hasSize(4);
        assertThat(detail.path("snapshot").path("currency").asText()).isEqualTo("CNY");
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
        String projectBudgetPath = team + "/projects/" + projectId + "/budget";
        long oldProject = db.queryForObject("SELECT id FROM project WHERE team_id = ? AND name = ?", Long.class,
                teamId, FoundationSeedService.DEMO_PROJECT_NAMES.get(0));
        db.update("""
                INSERT INTO project_budget (team_id, project_id, project_limit, confirmed_expense, occupied_budget)
                VALUES (?, ?, 50, 0, 0)
                """, teamId, oldProject);
        JsonNode oldBudget = get(team + "/projects/" + oldProject + "/budget", owner);
        assertThat(oldBudget.has("currency")).isFalse();
        money(oldBudget, "projectLimit", "50");
        assertThat(data(send("PUT", projectBudgetPath, owner, Map.of("projectLimit", 200)), 200)
                .path("currency").asText()).isEqualTo("CNY");
        assertThat(get(projectBudgetPath, owner).path("currency").asText()).isEqualTo("CNY");

        var rejectedBudget = send("PUT", team + "/budget", owner, Map.of("totalBudget", 200, "currency", "HKD"));
        assertThat(rejectedBudget.statusCode()).isEqualTo(409);
        assertThat(json.readTree(rejectedBudget.body()).path("code").asText()).isEqualTo("CURRENCY_MISMATCH");
        JsonNode budget = data(send("PUT", team + "/budget", owner,
                Map.of("totalBudget", 200, "currency", "cny")), 200);
        assertThat(budget.path("currency").asText()).isEqualTo("CNY");
        assertThat(data(send("PUT", projectBudgetPath, owner, Map.of("projectLimit", 200)), 200)
                .path("currency").asText()).isEqualTo("CNY");

        JsonNode added = post(team + "/members", owner,
                Map.of("username", FoundationSeedService.DEMO_UNJOINED_USERNAME), 201);
        assertThat(added.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(added.path("username").asText()).isEqualTo(FoundationSeedService.DEMO_UNJOINED_USERNAME);

        JsonNode selection = post("/recommendation-requests", member, Map.of("content", "单卡 H100 演示选型",
                "rentalDurationHours", 10, "budgetAmount", 100, "currency", "CNY",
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
        assertThat(expense.path("currency").asText()).isEqualTo("CNY");
        assertThat(expense.path("simulatedBusinessData").asBoolean()).isTrue();
        long expenseId = expense.path("expenseId").asLong();
        String settlementOperation = "demo-rental-06-settle";
        JsonNode confirmation = post("/expenses/" + expenseId + "/confirmation", owner,
                Map.of("operationNumber", settlementOperation), 200);
        assertThat(confirmation.path("currency").asText()).isEqualTo("CNY");
        money(confirmation, "confirmedAmount", "75");
        money(confirmation, "releasedAmount", "25");

        String newerSource = "https://first.example/quote-updated";
        Instant newerVerification = verifiedAt.plusSeconds(30);
        post("/admin/offers/" + selected + "/quotes", admin, Map.of("sourceUrl", newerSource,
                "verifiedAt", newerVerification.toString(), "currency", "CNY", "billingMode", "PER_GPU_HOUR",
                "unitPrice", 6, "mandatoryFee", 0), 201);

        String history = team + "/rental-history";
        JsonNode detail = get(history + "/" + application, owner);
        assertThat(detail.path("currency").asText()).isEqualTo("CNY");
        assertThat(detail.path("snapshot").path("currency").asText()).isEqualTo("CNY");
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
            assertThat(row.path("currency").asText()).isEqualTo("CNY");
            money(row, "amountBefore", before);
            money(row, "amountAfter", after);
        });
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
        return post("/admin/gpu-models", admin, Map.of("name", MODEL, "parameters", "24 GB", "sourceUrl", source),
                201).path("gpuModelId").asLong();
    }

    private long platform(String name, String source) throws Exception {
        return post("/admin/platforms", admin, Map.of("name", name, "sourceUrl", source,
                "mainlandChinaVerified", true), 201)
                .path("platformId").asLong();
    }

    private String csvRow(long platform, long gpu, String config, String source, String entry, Instant verified,
                          String rate, String mandatoryFee) {
        return String.join(",", Long.toString(platform), Long.toString(gpu), "1", config, source, entry, source,
                verified.toString(), "CNY", "PER_GPU_HOUR", rate, "", "", mandatoryFee);
    }

    private JsonNode importOffers(String row) throws Exception {
        JsonNode items = importCsv(CSV_HEADER + "\n" + row + "\n");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).path("status").asText()).isEqualTo("REGISTERED");
        return items;
    }

    private JsonNode importCsv(String csv) throws Exception {
        var request = request("/admin/offer-imports", admin).header("Content-Type", "text/csv; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(csv)).build();
        return data(http.send(request, HttpResponse.BodyHandlers.ofString()), 200).path("items");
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
