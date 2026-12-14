package com.computenexus.service;

import com.computenexus.common.ClockProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.regex.Pattern;

/** 采集 Runpod Secure Cloud 单卡 H100 SXM 的公开按需算力单价。 */
public final class RunpodH100Collector implements ThirdPlatformCollector {

    private static final URI PRICING_PAGE = URI.create("https://www.runpod.io/pricing");
    private static final String PRODUCT_ID = "https://www.runpod.io/pricing/#gpu-h100-sxm";
    private static final Pattern JSON_LD = Pattern.compile(
            "(?s)<script\\b[^>]*\\btype=\"application/ld\\+json\"[^>]*>(.*?)</script>");

    private final ObjectMapper objectMapper;
    private final ClockProvider clockProvider;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public RunpodH100Collector(ObjectMapper objectMapper, ClockProvider clockProvider) {
        this.objectMapper = objectMapper;
        this.clockProvider = clockProvider;
    }

    @Override
    public QuoteCollectionResult collect(QuoteCollectionTarget target) {
        if (!"Runpod".equals(target.platformName()) || target.gpuCount() != 1
                || !PRODUCT_ID.equals(target.offerSourceUrl())) {
            throw new IllegalArgumentException("采集目标须为 Runpod 单卡 H100 SXM 方案");
        }
        var request = HttpRequest.newBuilder(PRICING_PAGE).timeout(Duration.ofSeconds(20)).GET().build();
        try {
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Runpod 定价页返回 HTTP " + response.statusCode());
            }
            BigDecimal price = secureCloudRate(response.body());
            Instant verifiedAt = clockProvider.now().truncatedTo(ChronoUnit.SECONDS);
            // 容器盘另行计费。公开算力单价无法确定该方案的全部必收项。
            return new QuoteCollectionResult(target.offerId(), PRICING_PAGE.toString(), verifiedAt, "USD",
                    CostEstimateService.BILLING_MODE_PER_GPU, price, null, null, null);
        } catch (IOException e) {
            throw new IllegalStateException("无法读取 Runpod 定价页", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Runpod 报价采集被中断", e);
        }
    }

    private BigDecimal secureCloudRate(String page) throws IOException {
        var scripts = JSON_LD.matcher(page);
        while (scripts.find()) {
            for (JsonNode product : objectMapper.readTree(scripts.group(1)).path("@graph")) {
                if (!PRODUCT_ID.equals(product.path("@id").asText())) {
                    continue;
                }
                for (JsonNode offer : product.path("offers").path("offers")) {
                    if ("Secure Cloud".equals(offer.path("name").asText())
                            && "USD".equals(offer.path("priceCurrency").asText())) {
                        String price = offer.path("price").asText();
                        if (price.matches("[0-9]+(?:\\.[0-9]{1,2})?")) {
                            BigDecimal amount = new BigDecimal(price);
                            if (amount.signum() > 0) {
                                return amount;
                            }
                        }
                    }
                }
            }
        }
        throw new IllegalStateException("Runpod 定价页缺少 H100 SXM Secure Cloud 美元单价");
    }
}
