package com.computenexus.comparison;

import com.computenexus.common.ClockProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 03 票验收：一次对比展示去重后的方案与配套条件（POST /api/v1/offer-comparisons）。
 *
 * <p>使用真实内嵌容器 + 真实 H2 + Flyway 迁移，全部请求走真实 HTTP，不带会话 Cookie。
 * 测试数据直接写入迁移后的表（platform / gpu_model / offer / reference_quote），
 * 每个用例前清空这四张表；时钟固定为 {@link #NOW}，使报价有效性判定可复现。
 *
 * <p>验收口径（比价规格第 2、4、5 节与规格复核清单）：请求先检查方案编号至多 20 条再按
 * 编号去重，重复编号只展示一次；每条方案返回配置、费用结果（预计总费用或已知费用与
 * 待确认项，口径与 01、02 票一致）与官方入口可用性；未知方案整单 404 / OFFER_NOT_FOUND。
 * 用户明确的 CPU、内存、存储最低要求按已确认口径不解析自由文本 configuration，
 * 每项匹配结果一律标记「无法判定」，不计达标也不计不达标。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(OfferComparisonTest.FixedClockConfig.class)
class OfferComparisonTest {

    /** 固定当前时刻：2026-12-12T00:00:00Z。 */
    private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");

    private static final String CONFIG = "AMD EPYC 7B13 64 vCPU / 512GB / 2TB NVMe";

    /** 规格第 5 节：每次对比至多 20 条方案编号。 */
    private static final int MAX_COMPARISON_SIZE = 20;

    @TestConfiguration
    static class FixedClockConfig {

        @Bean
        @Primary
        ClockProvider fixedClockProvider() {
            return new ClockProvider(Clock.fixed(NOW, ZoneOffset.UTC));
        }
    }

    /** 同一测试内多次建方案时的唯一序号，保证来源链接不触发唯一约束。 */
    private int offerSequence = 0;

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeEach
    @AfterEach
    void cleanOfferTables() {
        // 共享 H2 内存库在测试类之间保留数据：按外键方向先清明细表。
        jdbcTemplate.update("DELETE FROM reference_quote");
        jdbcTemplate.update("DELETE FROM offer");
        jdbcTemplate.update("DELETE FROM gpu_model");
        jdbcTemplate.update("DELETE FROM platform");
    }

    @Test
    void comparisonDeduplicatesAndShowsConfigurationCostAndEntry() throws Exception {
        // 一次对比含三类方案：报价齐全（预计总费用）、无报价（仍可查看配置）、重复编号。
        OfferRow complete = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                new BigDecimal("5.00"), validQuote());
        OfferRow noQuote = insertOfferWithoutQuote();

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                "{\"offerIds\":[%d,%d,%d],\"durationHours\":10,\"quantity\":3}"
                        .formatted(complete.id(), noQuote.id(), complete.id()));
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode data = dataOf(response);

        // 按编号去重：同一编号只出现一次，保持首次出现的顺序。
        JsonNode offers = data.path("offers");
        assertThat(offers).hasSize(2);
        assertThat(offers.get(0).path("offerId").asLong()).isEqualTo(complete.id());
        assertThat(offers.get(1).path("offerId").asLong()).isEqualTo(noQuote.id());

        // 报价齐全的方案：配置、预计总费用与已确认可用的官方入口一起返回。
        JsonNode completeView = offers.get(0);
        assertThat(completeView.path("configuration").asText()).isEqualTo(CONFIG);
        assertThat(completeView.path("platformName").asText()).isEqualTo("对比平台");
        assertThat(completeView.path("gpuModelName").asText()).isEqualTo("NVIDIA A100 80GB");
        assertThat(completeView.path("gpuCount").asInt()).isEqualTo(8);
        assertThat(completeView.path("entryStatus").asText()).isEqualTo("CONFIRMED_AVAILABLE");
        assertThat(completeView.path("rentalEntryUrl").asText()).isEqualTo(complete.entryUrl());
        // 费用结果沿用 01 票口径：12.50 × 3 × 10 + 30.00 + 5.00 = 410.00。
        JsonNode completeCost = completeView.path("cost");
        assertThat(completeCost.path("quoteStatus").asText()).isEqualTo("VALID");
        assertThat(completeCost.path("currency").asText()).isEqualTo("CNY");
        assertThat(completeCost.path("verifiedAt").asText()).isEqualTo("2026-12-11T22:00:00Z");
        assertThat(completeCost.path("estimatedTotalCost").decimalValue())
                .isEqualByComparingTo(new BigDecimal("410.00"));
        assertThat(completeCost.has("knownCost")).isFalse();

        // 缺有效报价的方案：配置仍可查看，费用按 02 票口径返回待确认项。
        JsonNode noQuoteView = offers.get(1);
        assertThat(noQuoteView.path("configuration").asText()).isEqualTo(CONFIG);
        assertThat(noQuoteView.path("rentalEntryUrl").asText()).isEqualTo(noQuote.entryUrl());
        JsonNode noQuoteCost = noQuoteView.path("cost");
        assertThat(noQuoteCost.path("quoteStatus").asText()).isEqualTo("PENDING_VERIFICATION");
        assertThat(noQuoteCost.has("estimatedTotalCost")).isFalse();
        assertThat(pendingItemsOf(noQuoteCost)).containsExactly("有效报价");

        // 未提出配套要求时，响应不含要求匹配结果。
        assertThat(completeView.has("requirementMatches")).isFalse();
        assertThat(noQuoteView.has("requirementMatches")).isFalse();
    }

    @Test
    void explicitRequirementsAreReportedAsUndetermined() throws Exception {
        // 已确认口径：configuration 是自由文本，无法可靠提供数值与单位，
        // 每项最低要求的匹配结果一律「无法判定」，不计达标也不计不达标。
        OfferRow offer = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                new BigDecimal("5.00"), validQuote());

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                ("{\"offerIds\":[%d],\"requiredConditions\":{\"minCpu\":\"64 vCPU\","
                        + "\"minMemory\":\"512GB\",\"minStorage\":\"2TB\"}}")
                        .formatted(offer.id()));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode offerView = dataOf(response).path("offers").get(0);

        JsonNode matches = offerView.path("requirementMatches");
        assertThat(matches).hasSize(3);
        List<String> conditions = new ArrayList<>();
        List<String> results = new ArrayList<>();
        matches.forEach(match -> {
            conditions.add(match.path("condition").asText());
            results.add(match.path("result").asText());
        });
        assertThat(conditions).containsExactlyInAnyOrder("CPU", "内存", "存储");
        assertThat(results).containsOnly("UNDETERMINED");
        // 用户原话回显，供并排查看时展示要求与差距说明。
        assertThat(matches.get(0).path("requested").asText()).isIn("64 vCPU", "512GB", "2TB");

        // 无法判定不是达标：响应不含任何「达标」标记。
        assertThat(offerView.path("requirementMatches").toString()).doesNotContain("SATISFIED");
    }

    @Test
    void twentyOffersAreAccepted() throws Exception {
        // 边界：恰好 20 条不同编号，全部成功返回。
        long[] ids = new long[MAX_COMPARISON_SIZE];
        StringBuilder idList = new StringBuilder();
        for (int i = 0; i < MAX_COMPARISON_SIZE; i++) {
            ids[i] = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                    new BigDecimal("5.00"), validQuote()).id();
            if (i > 0) {
                idList.append(',');
            }
            idList.append(ids[i]);
        }

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                "{\"offerIds\":[" + idList + "]}");
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode offers = dataOf(response).path("offers");
        assertThat(offers).hasSize(MAX_COMPARISON_SIZE);
        for (int i = 0; i < MAX_COMPARISON_SIZE; i++) {
            assertThat(offers.get(i).path("offerId").asLong()).isEqualTo(ids[i]);
        }
    }

    @Test
    void twentyOneOfferIdsAreRejectedBeforeDeduplication() throws Exception {
        // 规格口径：先检查编号至多 20 条，再按编号去重。
        // 21 个原始编号即使含重复也超限，返回 400 / INVALID_INPUT。
        OfferRow offer = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                new BigDecimal("5.00"), validQuote());
        StringJoiner idList = new StringJoiner(",");
        for (int i = 0; i < 20; i++) {
            idList.add(String.valueOf(offer.id()));
        }
        idList.add("99999");

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                "{\"offerIds\":[" + idList + "]}");
        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("INVALID_INPUT");
        assertThat(body.path("data").isNull() || body.path("data").isMissingNode()).isTrue();
    }

    @Test
    void unknownOfferIdFailsWholeRequestWith404() throws Exception {
        // 未知方案编号：整单 404 / OFFER_NOT_FOUND，不做部分成功。
        OfferRow offer = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                new BigDecimal("5.00"), validQuote());

        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                "{\"offerIds\":[%d,99999]}".formatted(offer.id()));
        assertThat(response.statusCode()).isEqualTo(404);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("OFFER_NOT_FOUND");
    }

    @Test
    void malformedOfferIdsAndUsageAreRejected() throws Exception {
        // 非数字、非正整数编号与空列表都是非法输入。
        for (String offerIds : new String[] {"[\"abc\"]", "[\"0\"]", "[\"-1\"]", "[]"}) {
            HttpResponse<String> response = post("/api/v1/offer-comparisons",
                    "{\"offerIds\":" + offerIds + "}");
            assertThat(response.statusCode()).as("offerIds=%s -> %s", offerIds, response.body()).isEqualTo(400);
            JsonNode body = objectMapper.readTree(response.body());
            assertThat(body.path("code").asText()).as("body=%s", response.body()).isEqualTo("INVALID_INPUT");
        }

        // 非法用量沿用 01 票口径：时长必须大于 0。
        OfferRow offer = insertOfferWithQuote(new BigDecimal("12.50"), new BigDecimal("30.00"),
                new BigDecimal("5.00"), validQuote());
        HttpResponse<String> response = post("/api/v1/offer-comparisons",
                "{\"offerIds\":[%d],\"durationHours\":0}".formatted(offer.id()));
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("INVALID_INPUT");
    }

    private Instant validQuote() {
        return NOW.minus(Duration.ofHours(2));
    }

    private List<String> pendingItemsOf(JsonNode data) {
        List<String> items = new ArrayList<>();
        data.path("pendingItems").forEach(item -> items.add(item.asText()));
        return items;
    }

    private JsonNode dataOf(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("0");
        return body.path("data");
    }

    private HttpResponse<String> post(String path, String jsonBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** 建方案时写入库内的编号与官方租赁入口地址，供验收断言使用。 */
    private record OfferRow(long id, String entryUrl) {
    }

    private OfferRow insertOfferWithQuote(BigDecimal unitPrice, BigDecimal fixedFee,
                                          BigDecimal mandatoryFee, Instant verifiedAt) {
        long platformId = insertPlatform("https://quote.example");
        long gpuModelId = insertGpuModel("https://vendor.example/a100");
        String slug = "a100x8-" + (++offerSequence);
        String entryUrl = "https://rent.example/entry/" + slug;
        jdbcTemplate.update("INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, "
                        + "source_url, rental_entry_url, entry_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                platformId, gpuModelId, 8, CONFIG,
                "https://quote.example/offers/" + slug, entryUrl, "CONFIRMED_AVAILABLE");
        Long offerId = jdbcTemplate.queryForObject(
                "SELECT id FROM offer WHERE source_url = ?", Long.class,
                "https://quote.example/offers/" + slug);
        assertThat(offerId).isNotNull();

        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO reference_quote (offer_id, source_url, currency, billing_mode, unit_price, "
                            + "fixed_fee, billing_quantity, mandatory_fee, verified_at, expires_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
            statement.setLong(1, offerId);
            statement.setString(2, "https://quote.example/quotes/" + slug);
            statement.setString(3, "CNY");
            statement.setString(4, "PER_GPU_HOUR");
            statement.setBigDecimal(5, unitPrice);
            statement.setBigDecimal(6, fixedFee);
            // 计费用量仅登记参考，估算不使用。
            statement.setBigDecimal(7, new BigDecimal("8.0000"));
            statement.setBigDecimal(8, mandatoryFee);
            statement.setTimestamp(9, Timestamp.from(verifiedAt));
            statement.setTimestamp(10, Timestamp.from(verifiedAt.plus(Duration.ofHours(24))));
            return statement;
        });
        return new OfferRow(offerId, entryUrl);
    }

    private OfferRow insertOfferWithoutQuote() {
        long platformId = insertPlatform("https://no-quote.example");
        long gpuModelId = insertGpuModel("https://vendor.example/a100");
        String slug = "a100x8-noquote-" + (++offerSequence);
        String entryUrl = "https://rent.example/entry/" + slug;
        jdbcTemplate.update("INSERT INTO offer (platform_id, gpu_model_id, gpu_count, configuration, "
                        + "source_url, rental_entry_url, entry_status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                platformId, gpuModelId, 8, CONFIG,
                "https://no-quote.example/offers/" + slug, entryUrl, "CONFIRMED_AVAILABLE");
        Long offerId = jdbcTemplate.queryForObject("SELECT id FROM offer WHERE source_url = ?",
                Long.class, "https://no-quote.example/offers/" + slug);
        assertThat(offerId).isNotNull();
        return new OfferRow(offerId, entryUrl);
    }

    private long insertPlatform(String sourceUrl) {
        // 幂等插入：同一测试内多个方案复用同一平台记录，避免唯一约束冲突。
        jdbcTemplate.update("MERGE INTO platform (name, source_url, quote_validity_hours, mainland_china_verified) KEY (source_url) "
                + "VALUES (?, ?, ?, TRUE)", "对比平台", sourceUrl, 24);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM platform WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }

    private long insertGpuModel(String sourceUrl) {
        jdbcTemplate.update("MERGE INTO gpu_model (name, parameters, source_url) KEY (source_url) "
                + "VALUES (?, ?, ?)", "NVIDIA A100 80GB", "80GB HBM2e", sourceUrl);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM gpu_model WHERE source_url = ?",
                Long.class, sourceUrl);
        assertThat(id).isNotNull();
        return id;
    }
}
