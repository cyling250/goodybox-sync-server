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

/**
 * 写体上限（协议 §1：413，上限 1MB）：带 Content-Length 的请求在门口拒绝。
 * 分块传输由 Tomcat maxSwallowSize=1MB 兜底截断（application.yml）。
 */
@Component
@Order(1)
public class BodyLimitFilter implements Filter {

    public static final long MAX_BYTES = 1024L * 1024L;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (request instanceof HttpServletRequest req && response instanceof HttpServletResponse res) {
            String len = req.getHeader("Content-Length");
            if (len != null) {
                try {
                    if (Long.parseLong(len) > MAX_BYTES) {
                        res.setStatus(413);
                        res.setContentType("application/json;charset=UTF-8");
                        res.getWriter().write("{\"error\":\"请求体超限（上限 1MB）\"}");
                        return;
                    }
                } catch (NumberFormatException ignored) {
                    // 非数字长度交由容器处理
                }
            }
        }
        chain.doFilter(request, response);
    }
}
