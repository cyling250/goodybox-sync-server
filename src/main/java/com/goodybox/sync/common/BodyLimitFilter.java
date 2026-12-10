package com.goodybox.sync.common;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 写体上限（协议 §1：413，上限 1MB）。判定口径三分：
 * ① 带 Content-Length → 逐字节数值门口判断（原有路径，行为零变化）；
 * ② 无长度头的分块传输（Transfer-Encoding）→ 门口整段读入计数，超 1MB 当场
 *    413，未超限以缓冲体放行。不在读体中途抛异常：实测 Jackson+Spring 6.1 会
 *    把读流期间的任何异常（含 RuntimeException）包成 HttpMessageNotReadableException
 *    落 400，破坏 413 契约——计数必须在 Filter 层就地完成；
 * ③ 无任何长度声明（RFC 上应为空体）且 POST/PUT → 无法预先限流，门口 413。
 * GET/HEAD 等无体方法零影响；拒收后的残余吞量由 Tomcat max-swallow-size=2MB
 * 收口（application.yml，仅残余吞量上限，不参与 1MB 判定）。
 */
@Component
@Order(1)
public class BodyLimitFilter implements Filter {

    public static final long MAX_BYTES = 1024L * 1024L;

    private static final String LIMIT_MSG = "请求体超限（上限 1MB）";
    private static final String LIMIT_JSON = "{\"error\":\"" + LIMIT_MSG + "\"}";

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (request instanceof HttpServletRequest req && response instanceof HttpServletResponse res) {
            String len = req.getHeader("Content-Length");
            if (len != null) {
                try {
                    if (Long.parseLong(len) > MAX_BYTES) {
                        reject(res);
                        return;
                    }
                } catch (NumberFormatException ignored) {
                    // 非数字长度交由容器处理
                }
            } else if (req.getHeader("Transfer-Encoding") != null) {
                // 分块传输无长度头：门口整段读入，超限已就地 413（readChunkedBody 返回 null）
                byte[] body = readChunkedBody(req, res);
                if (body == null) {
                    return;
                }
                chain.doFilter(new BufferedBodyRequest(req, body), response);
                return;
            } else if (isWriteMethod(req.getMethod())) {
                // 无任何长度声明即无法预先限流：写体方法按上限语义门口拒绝
                reject(res);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    /** 写体语义：POST/PUT（GET/HEAD 等无体方法零影响） */
    private static boolean isWriteMethod(String method) {
        return "POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method);
    }

    private static void reject(HttpServletResponse res) throws IOException {
        res.setStatus(413);
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write(LIMIT_JSON);
    }

    /** 分块体整段读入并计数，超 1MB 当场 413（与 Content-Length 路径同一出口）返回 null */
    private static byte[] readChunkedBody(HttpServletRequest req, HttpServletResponse res) throws IOException {
        ServletInputStream in = req.getInputStream();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] rb = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(rb)) != -1) {
            total += n;
            if (total > MAX_BYTES) {
                reject(res);
                return null;
            }
            buf.write(rb, 0, n);
        }
        return buf.toByteArray();
    }

    /** 分块请求包装：体已在门口读入缓冲，读流从缓冲回放 */
    private static final class BufferedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        BufferedBodyRequest(HttpServletRequest req, byte[] body) {
            super(req);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream buf = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return buf.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return buf.read(b, off, len);
                }

                @Override
                public boolean isFinished() {
                    return buf.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(jakarta.servlet.ReadListener listener) {
                    // 阻塞式回放，不支持异步读监听
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(new ByteArrayInputStream(body), StandardCharsets.UTF_8));
        }
    }
}
