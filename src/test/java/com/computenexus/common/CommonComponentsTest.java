package com.computenexus.common;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 公共组件单元测试：统一返回体、错误码、业务异常、时钟提供者。
 */
class CommonComponentsTest {

    @Test
    void resultSuccessCarriesDataAndCode() {
        Result<String> result = Result.success("ok");

        assertThat(result.getCode()).isEqualTo("0");
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getData()).isEqualTo("ok");
        assertThat(result.getMessage()).isNull();
    }

    @Test
    void resultFailureCarriesErrorCodeAndMessage() {
        Result<Void> result = Result.failure(ErrorCode.BAD_REQUEST, "参数缺失");

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getCode()).isEqualTo(ErrorCode.BAD_REQUEST.getCode());
        assertThat(result.getMessage()).isEqualTo("参数缺失");
    }

    @Test
    void errorCodeExposesCodeAndHttpStatus() {
        assertThat(ErrorCode.BAD_REQUEST.getCode()).isEqualTo("400");
        assertThat(ErrorCode.BAD_REQUEST.getHttpStatus()).isEqualTo(400);
        assertThat(ErrorCode.INTERNAL_ERROR.getCode()).isEqualTo("500");
    }

    @Test
    void bizExceptionCarriesErrorCodeAndMessage() {
        BizException ex = new BizException(ErrorCode.NOT_FOUND, "项目不存在");

        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
        assertThat(ex.getMessage()).isEqualTo("项目不存在");
    }

    @Test
    void clockProviderUsesInjectedClock() {
        Instant fixed = Instant.parse("2026-01-01T00:00:00Z");
        ClockProvider provider = new ClockProvider(Clock.fixed(fixed, ZoneOffset.UTC));

        assertThat(provider.now()).isEqualTo(fixed);
    }
}
