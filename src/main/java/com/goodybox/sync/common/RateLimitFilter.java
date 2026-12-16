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
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * /auth/* 限速过滤（协议 §1：每 IP 每分钟 10 次，超限 429）。
 * 排在写体上限之后（@Order 2）：先拒超限体再计限速，不白耗配额。
 * 429 拒绝旁路记登录日志（filter 不读 body，username 恒空串）。
 * 匹配键取路由侧解码口径：getRequestURI() 未经 URL 解码且含分号参数，而
 * PathPatternParser 逐段剥分号参数并解码后才匹配——两套口径若不对齐，
 * /auth/l%6Fgin、/auth/login;x=1 这类变体可绕过限速却仍命中 handler。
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
            if (AUTH_PATH.matcher(routingPath(req)).matches()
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

    /**
     * 还原路由侧匹配键：先按原始路径逐段剥分号参数，再做一次 URL 解码。
     * 先剥后解码的顺序不可反：Spring 只认原始 ';' 为参数分隔符（编码形式 %3B
     * 是段内容的一部分），解码后再剥会把 %3B 误判成分号。残余的双编码变体
     * （如 %256C→%6C）解码一次后仍不是明文路径，路由侧同样不识别（404），无需处理。
     */
    private static String routingPath(HttpServletRequest req) {
        String uri = req.getRequestURI();
        if (uri == null) {
            return "";
        }
        String[] raw = uri.split("/", -1);
        for (int i = 0; i < raw.length; i++) {
            int semi = raw[i].indexOf(';');
            if (semi >= 0) {
                raw[i] = raw[i].substring(0, semi);
            }
        }
        try {
            return UriUtils.decode(String.join("/", raw), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // 畸形百分号序列：路由侧同样不识别（404），按原文返回即不命中限速
            return uri;
        }
    }
}
