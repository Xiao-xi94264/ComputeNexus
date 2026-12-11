package com.computenexus.common;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/**
 * 时钟提供者。注入 {@link Clock} 以便测试与业务统一取时间，避免直接调用 {@code Instant.now()}。
 */
@Component
public class ClockProvider {

    private final Clock clock;

    public ClockProvider() {
        this(Clock.systemUTC());
    }

    public ClockProvider(Clock clock) {
        this.clock = clock;
    }

    public Instant now() {
        return Instant.now(clock);
    }
}
