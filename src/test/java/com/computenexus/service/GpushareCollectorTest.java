package com.computenexus.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 恒源云价格表解析：只认「卡型 + 24GB 显存 + 首个「元」金额」这一行的青铜档单价，
 * 页面缺少该行时明确失败，不用别的卡型价格顶替。
 */
class GpushareCollectorTest {

    @Test
    void readsBronzeTierRateOfRtx3090() {
        String page = """
                <table>
                  <tr><td>GeForce RTX 3080</td><td>10GB</td><td>1.14元</td><td>1.08元</td><td>1.02元</td></tr>
                  <tr>
                      <td>GeForce RTX 3090</td>
                      <td>24GB</td>
                      <td>1.71元</td>
                      <td>1.62元</td>
                      <td> <font style="color: red"><b>1.53元</b></font> </td>
                  </tr>
                </table>
                """;

        assertThat(GpushareCollector.hourlyRate(page)).isEqualByComparingTo(new BigDecimal("1.71"));
    }

    @Test
    void failsWhenPageHasNoRtx3090Row() {
        String page = "<tr><td>GeForce RTX 3080</td><td>10GB</td><td>1.14元</td></tr>";

        assertThatThrownBy(() -> GpushareCollector.hourlyRate(page))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RTX 3090");
    }

    @Test
    void failsWhenRowCarriesAnotherMemorySize() {
        String page = "<tr><td>GeForce RTX 3090</td><td>48GB</td><td>3.20元</td></tr>";

        assertThatThrownBy(() -> GpushareCollector.hourlyRate(page))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void failsWhenPageIsEmpty() {
        assertThatThrownBy(() -> GpushareCollector.hourlyRate(null))
                .isInstanceOf(IllegalStateException.class);
    }
}