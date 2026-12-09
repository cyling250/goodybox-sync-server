package com.goodybox.sync.common;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * /auth/* 限速过滤（协议 §1：每 IP 每分钟 10 次，超限 429）。
 * 排在写体上限之后（@Order 2）：先拒超限体再计限速，不白耗配额。
 */
@Component
@Order(2)
public class RateLimitFilter implements Filter {

    private static final Pattern AUTH_PATH = Pattern.compile("^/api/v1/auth/(register|login|logout|password)$");

    private final RateLimiter limiter;

    public RateLimitFilter(RateLimiter limiter) {
        this.limiter = limiter;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (request instanceof HttpServletRequest req && response instanceof HttpServletResponse res) {
            if (AUTH_PATH.matcher(req.getRequestURI()).matches()
                    && !limiter.allow(req.getRemoteAddr(), System.currentTimeMillis())) {
                res.setStatus(429);
                res.setContentType("application/json;charset=UTF-8");
                res.getWriter().write("{\"error\":\"请求过于频繁，稍后再试\"}");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
