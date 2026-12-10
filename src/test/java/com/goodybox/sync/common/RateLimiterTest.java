package com.goodybox.sync.common;

import com.goodybox.sync.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RateLimiter 纯单测（无 Spring 上下文）：时间注入 nowMs。
 * 取证限速判定语义（窗口累计 / deny 不续期 / 过期重置）与惰性清理行为。
 */
class RateLimiterTest {

    private RateLimiter limiter;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties();
        props.setAuthRateLimit(10);
        limiter = new RateLimiter(props);
    }

    @Test
    void withinWindow_countsUpToLimit() {
        // 窗口内累计：limit=10 时第 1..10 次放行，第 11 次起拒绝
        for (int i = 1; i <= 10; i++) {
            assertThat(limiter.allow("1.2.3.4", 0)).isTrue();
        }
        assertThat(limiter.allow("1.2.3.4", 0)).isFalse();
        assertThat(limiter.allow("1.2.3.4", 59_999)).isFalse();
        assertThat(limiter.windowCount()).isEqualTo(1);
    }

    @Test
    void expiredWindow_releasedAndRecounted() {
        // 过期解禁：nowMs+60_000 起 allow 恢复 true 且新窗口重新计数
        for (int i = 0; i < 10; i++) {
            assertThat(limiter.allow("1.2.3.4", 0)).isTrue();
        }
        assertThat(limiter.allow("1.2.3.4", 0)).isFalse();
        assertThat(limiter.allow("1.2.3.4", 60_000)).isTrue();
        for (int i = 0; i < 9; i++) {
            assertThat(limiter.allow("1.2.3.4", 60_000)).isTrue();
        }
        assertThat(limiter.allow("1.2.3.4", 60_000)).isFalse();
    }

    @Test
    void denyDoesNotRenew_windowStartFixed() {
        // deny 不续期：超限后持续请求，窗口起点不后移——60s 边界准时解禁，
        // 不允许"一直被打就一直限"（若续期，起点后移到 30_000，60_000 仍会被拒）
        for (int i = 0; i < 10; i++) {
            assertThat(limiter.allow("1.2.3.4", 0)).isTrue();
        }
        for (long t = 1_000; t <= 30_000; t += 1_000) {
            assertThat(limiter.allow("1.2.3.4", t)).isFalse();
        }
        assertThat(limiter.allow("1.2.3.4", 59_999)).isFalse();
        assertThat(limiter.allow("1.2.3.4", 60_000)).isTrue();
    }

    @Test
    void lazyCleanup_purgesExpiredOneShotIps() {
        // 惰性清理：灌超过阈值（1024）个一次性过期 IP，触发一次 allow 后全部清走
        for (int i = 0; i < 1100; i++) {
            assertThat(limiter.allow("one-shot-" + i, 0)).isTrue();
        }
        assertThat(limiter.windowCount()).isEqualTo(1100);
        assertThat(limiter.allow("trigger", 60_000)).isTrue();
        // 只剩触发者一个条目，一次性 IP 零残留
        assertThat(limiter.windowCount()).isEqualTo(1);
    }
}
