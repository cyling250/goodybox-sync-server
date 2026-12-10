package com.goodybox.sync.common;

import com.goodybox.sync.config.AppProperties;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * /auth/* 限速（协议 §1：每 IP 每分钟 10 次，判定 + 记账一体）。
 * allow 计一次；deny 不计（超限持续期内的重复请求不续期窗口）。
 * 窗口表惰性清理：规模超阈值时顺手清掉过期条目，防公网扫描产生的一次性 IP
 * 缓慢无界增长（清理只删"下次访问也会被判过期"的条目，判定语义零变化）。
 */
@Component
public class RateLimiter {

    private record Window(long start, int count) {
    }

    /** 惰性清理触发阈值：窗口条目数超过此值时执行一遍过期清扫 */
    private static final int CLEANUP_THRESHOLD = 1024;

    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final int limit;

    public RateLimiter(AppProperties properties) {
        this.limit = properties.getAuthRateLimit();
    }

    public boolean allow(String ip, long nowMs) {
        if (windows.size() > CLEANUP_THRESHOLD) {
            windows.entrySet().removeIf(e -> nowMs - e.getValue().start() >= 60_000L);
        }
        Window w = windows.get(ip);
        if (w == null || nowMs - w.start() >= 60_000L) {
            windows.put(ip, new Window(nowMs, 1));
            return true;
        }
        if (w.count() >= limit) {
            return false;
        }
        windows.put(ip, new Window(w.start(), w.count() + 1));
        return true;
    }

    /** 测试辅助：清空窗口 */
    public void reset() {
        windows.clear();
    }

    /** 测试辅助：当前窗口条目数 */
    int windowCount() {
        return windows.size();
    }
}
