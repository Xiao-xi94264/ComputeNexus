package com.computenexus.service;

import com.computenexus.common.ClockProvider;
import com.computenexus.common.DomesticCurrency;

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
 * 采集恒源云（GPU算力云市场）单卡 RTX 3090 24GB 的公开按量算力单价（人民币）。
 *
 * <p>恒源云面向中国大陆提供服务、以人民币计价（ADR 0027、0028）。价格取自官网用户文档的
 * 公开价格表 {@code https://gpushare.com/docs/getting-started/car/}：表格按「卡型 / 显存 /
 * 青铜价 / 白银价 / 黄金价」列出，采集取第一档（青铜）公示价，会员折扣不在此处折算。
 */
public final class GpushareCollector implements ThirdPlatformCollector {

    /** 公开价格表地址：服务端渲染的静态文档页，价格明文可读。 */
    static final URI PRICING_PAGE = URI.create("https://gpushare.com/docs/getting-started/car/");

    /** 目标平台在系统中的名称，必须与平台登记名一致。 */
    private static final String PLATFORM_NAME = "恒源云";

    /** 价格表一行的前两个单元格是卡型与显存，紧随其后的第一个「元」金额即青铜档单价。 */
    private static final Pattern RTX_3090_RATE = Pattern.compile(
            "GeForce\\s+RTX\\s+3090\\s*</td>\\s*<td>\\s*24GB\\s*</td>\\s*<td>\\s*([0-9]+(?:\\.[0-9]{1,2})?)\\s*元",
            Pattern.DOTALL);

    private final ClockProvider clockProvider;

    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public GpushareCollector(ClockProvider clockProvider) {
        this.clockProvider = clockProvider;
    }

    @Override
    public QuoteCollectionResult collect(QuoteCollectionTarget target) {
        if (!PLATFORM_NAME.equals(target.platformName()) || target.gpuCount() != 1
                || !"https://gpushare.com/".equals(target.offerSourceUrl())) {
            throw new IllegalArgumentException("采集目标须为恒源云单卡 RTX 3090 24GB 方案");
        }
        var request = HttpRequest.newBuilder(PRICING_PAGE)
                .header("User-Agent", "Mozilla/5.0 (compatible; ComputeNexus/1.0)")
                .timeout(Duration.ofSeconds(20))
                .GET()
                .build();
        try {
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("恒源云价格页返回 HTTP " + response.statusCode());
            }
            BigDecimal price = hourlyRate(response.body());
            Instant verifiedAt = clockProvider.now().truncatedTo(ChronoUnit.SECONDS);
            // 公开价格表只覆盖算力单价：实例自带 20GB 空间、按量计费精确到秒，
            // 存储与网络是否另行计费需按实例配置核对，故固定费用与必收项留空待管理员补齐。
            return new QuoteCollectionResult(target.offerId(), PRICING_PAGE.toString(), verifiedAt,
                    DomesticCurrency.CNY, CostEstimateService.BILLING_MODE_PER_GPU, price, null, null, null);
        } catch (IOException e) {
            throw new IllegalStateException("无法读取恒源云价格页", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("恒源云报价采集被中断", e);
        }
    }

    /**
     * 从价格表页面取出 RTX 3090 24GB 的每小时人民币单价。
     *
     * @param page 价格表页面 HTML
     * @throws IllegalStateException 页面缺少该卡型的公示单价
     */
    static BigDecimal hourlyRate(String page) {
        Matcher matcher = RTX_3090_RATE.matcher(page == null ? "" : page);
        if (matcher.find()) {
            BigDecimal amount = new BigDecimal(matcher.group(1));
            if (amount.signum() > 0) {
                return amount;
            }
        }
        throw new IllegalStateException("恒源云价格页缺少 RTX 3090 24GB 每小时人民币单价");
    }
}