package com.goodybox.sync.common;

import com.goodybox.sync.config.AppProperties;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * /auth/* 限速（协议 §1：每 IP 每分钟 10 次，判定 + 记账一体）。
 * allow 计一次；deny 不计（超限持续期内的重复请求不续期窗口）。
 */
@Component
public class RateLimiter {

    private record Window(long start, int count) {
    }

    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final int limit;

    public RateLimiter(AppProperties properties) {
        this.limit = properties.getAuthRateLimit();
    }

    public boolean allow(String ip, long nowMs) {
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
}
