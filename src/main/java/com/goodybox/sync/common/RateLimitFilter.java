package com.goodybox.sync.common;

import com.goodybox.sync.auth.LoginLogResult;
import com.goodybox.sync.auth.LoginLogService;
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
 * 429 拒绝旁路记登录日志（filter 不读 body，username 恒空串）。
 */
@Component
@Order(2)
public class RateLimitFilter implements Filter {

    private static final Pattern AUTH_PATH = Pattern.compile("^/api/v1/auth/(register|login|logout|password)$");

    private final RateLimiter limiter;
    private final LoginLogService loginLogService;

    public RateLimitFilter(RateLimiter limiter, LoginLogService loginLogService) {
        this.limiter = limiter;
        this.loginLogService = loginLogService;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (request instanceof HttpServletRequest req && response instanceof HttpServletResponse res) {
            if (AUTH_PATH.matcher(req.getRequestURI()).matches()
                    && !limiter.allow(req.getRemoteAddr(), System.currentTimeMillis())) {
                // 审计旁路：限速拒绝留痕（record 内部 try/catch，失败不影响 429 响应）
                loginLogService.record("", req.getRemoteAddr(), LoginLogResult.RATE_LIMITED);
                res.setStatus(429);
                res.setContentType("application/json;charset=UTF-8");
                res.getWriter().write("{\"error\":\"" + ErrorMessages.RATE_LIMITED + "\"}");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
