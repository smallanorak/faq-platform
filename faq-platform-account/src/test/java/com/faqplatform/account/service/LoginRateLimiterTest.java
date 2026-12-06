package com.faqplatform.account.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** 登录按 IP 分钟窗口：限内放行、超限拒绝、下一分钟恢复。 */
class LoginRateLimiterTest {

    private Instant now = Instant.parse("2026-12-06T08:00:10Z");

    private final Clock clock = new Clock() {
        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };

    @Test
    void rejectsAfterLimitAndRecoversNextMinute() {
        LoginRateLimiter limiter = new LoginRateLimiter(3, clock);

        assertThat(limiter.tryAcquire("10.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire("10.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire("10.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire("10.0.0.1")).isFalse();
        assertThat(limiter.tryAcquire("10.0.0.2")).isTrue();

        now = now.plusSeconds(60);
        assertThat(limiter.tryAcquire("10.0.0.1")).isTrue();
    }

    @Test
    void nullIpSharesUnknownBucket() {
        LoginRateLimiter limiter = new LoginRateLimiter(1, clock);

        assertThat(limiter.tryAcquire(null)).isTrue();
        assertThat(limiter.tryAcquire("")).isFalse();
    }
}
