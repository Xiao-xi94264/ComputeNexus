package com.computenexus.service;

import com.computenexus.common.ClockProvider;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 采集 AutoDL 单卡 RTX 3090 24GB 的公开按量算力单价（人民币）。
 *
 * <p>AutoDL 面向中国大陆提供服务、以人民币计价（ADR 0027、0028）。价格取自官网
 * 「炼丹会员及租用价格」区块的公开挂牌价，会员折扣不在此处折算，按页面公示价格登记。
 */
public final class AutoDlCollector implements ThirdPlatformCollector {

    private static final URI PRICING_PAGE = URI.create("https://www.autodl.com/");

    private static final String PLATFORM_NAME = "AutoDL";

    /** 官网价格区块的卡型与挂牌价：卡型名之后紧跟「￥单价 /时」。 */
    private static final Pattern RTX_3090_RATE = Pattern.compile(
            "NVIDIA RTX 3090\\s*/\\s*24GB.*?￥\\s*([0-9]+(?:\\.[0-9]{1,2})?)\\s*/\\s*时",
            Pattern.DOTALL);

    private final ClockProvider clockProvider;

    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public AutoDlCollector(ClockProvider clockProvider) {
        this.clockProvider = clockProvider;
    }

    @Override
    public QuoteCollectionResult collect(QuoteCollectionTarget target) {
        if (!PLATFORM_NAME.equals(target.platformName()) || target.gpuCount() != 1
                || !PRICING_PAGE.toString().equals(target.offerSourceUrl())) {
            throw new IllegalArgumentException("采集目标须为 AutoDL 单卡 RTX 3090 24GB 方案");
        }
        var request = HttpRequest.newBuilder(PRICING_PAGE).timeout(Duration.ofSeconds(20)).GET().build();
        try {
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("AutoDL 官网价格页返回 HTTP " + response.statusCode());
            }
            BigDecimal price = hourlyRate(response.body());
            Instant verifiedAt = clockProvider.now().truncatedTo(ChronoUnit.SECONDS);
            // 数据盘、公网流量等是否另行计费需按实例配置核对，公开挂牌价只覆盖算力部分。
            return new QuoteCollectionResult(target.offerId(), PRICING_PAGE.toString(), verifiedAt,
                    com.computenexus.common.DomesticCurrency.CNY,
                    CostEstimateService.BILLING_MODE_PER_GPU, price, null, null, null);
        } catch (IOException e) {
            throw new IllegalStateException("无法读取 AutoDL 官网价格页", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("AutoDL 报价采集被中断", e);
        }
    }

    private BigDecimal hourlyRate(String page) {
        Matcher matcher = RTX_3090_RATE.matcher(page);
        if (matcher.find()) {
            BigDecimal amount = new BigDecimal(matcher.group(1));
            if (amount.signum() > 0) {
                return amount;
            }
        }
        throw new IllegalStateException("AutoDL 官网价格页缺少 RTX 3090 24GB 每小时人民币单价");
    }
}