package com.goodybox.sync;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HTTP 边界集成测试（批 4）：真 chunked 读写体路径 + 500 分支契约固化。
 * chunked 用原生 Socket 手写 HTTP 报文（明确 Transfer-Encoding: chunked，
 * 免去客户端库"是否真发 chunked"的歧义）；保持 keep-alive 让 Tomcat 自动
 * 按 Content-Length 出响应，读满即收——不用 Connection: close，避免服务端
 * 残体未吞完就断连的 RST 竞态。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HttpBoundaryTest extends AbstractApiTest {

    /** 测试专用 500 触发端点：仅本测试上下文存在 */
    @TestConfiguration
    static class BoomConfig {
        @Bean
        BoomController boomController() {
            return new BoomController();
        }
    }

    @RestController
    static class BoomController {
        @GetMapping("/test/boom")
        public Map<String, Object> boom() {
            throw new RuntimeException("boom");
        }
    }

    @Test
    void chunkedOverLimit_413() throws Exception {
        String t = register("chunkbig", "d");
        StringBuilder big = new StringBuilder("{\"items\":[{\"uuid\":\"bigchunk01\",\"type\":\"todo\",")
                .append("\"date\":\"2026-12-09\",\"title\":\"").append("x".repeat(1_200_000))
                .append("\",\"desc\":\"\",\"text\":\"\",\"done\":false,\"time\":\"\",\"remindMinutes\":-1,")
                .append("\"deleted\":false,\"updated_at\":1000}]}");
        String resp = sendChunked("/api/v1/sync/push", t,
                big.toString().getBytes(StandardCharsets.UTF_8), 64 * 1024);
        assertThat(resp).startsWith("HTTP/1.1 413");
        assertThat(resp).contains("请求体超限（上限 1MB）");
    }

    @Test
    void chunkedSmallBody_notRejected() throws Exception {
        String t = register("chunksmall", "d");
        // ≤1MB 分块体（8 字节一切，强制多块）正常处理，证明计数限流不误伤；
        // 空批量 push（T-135 砍 push 域后改走同步端点）回 {"applied":[],"cursor":0}
        String resp = sendChunked("/api/v1/sync/push", t,
                "{\"items\":[]}".getBytes(StandardCharsets.UTF_8), 8);
        assertThat(resp).startsWith("HTTP/1.1 200");
        assertThat(resp).contains("\"applied\":[]");
    }

    /** 无任何长度头的 GET：无体方法零影响，正常放行到路由（200） */
    @Test
    void getWithoutLengthHeaders_passesThrough() throws Exception {
        String resp = sendBareRequest("GET", "/api/v1/health");
        assertThat(resp).startsWith("HTTP/1.1 200");
        assertThat(resp).contains("\"ok\":true");
    }

    /** 无任何长度头的 PUT：写体方法门口即 413（无法预先限流，按上限语义拒绝） */
    @Test
    void putWithoutLengthHeaders_413() throws Exception {
        String resp = sendBareRequest("PUT", "/api/v1/sync/push");
        assertThat(resp).startsWith("HTTP/1.1 413");
        assertThat(resp).contains("请求体超限（上限 1MB）");
    }

    @Test
    void internalError_500() {
        // 500 分支契约：未知异常统一 {"error":"内部错误"}
        ResponseEntity<Map> r = api("GET", "/test/boom", null, null);
        assertThat(r.getStatusCode().value()).isEqualTo(500);
        assertThat(r.getBody().get("error")).isEqualTo("内部错误");
    }

    /** 手写裸请求（不带 Content-Length / Transfer-Encoding / 体），返回完整响应文本（读满定长体即收） */
    private String sendBareRequest(String method, String path) throws Exception {
        URI uri = URI.create(http.getRootUri());
        try (Socket socket = new Socket(uri.getHost(), uri.getPort())) {
            socket.setSoTimeout(15_000);
            OutputStream out = socket.getOutputStream();
            String head = method + " " + path + " HTTP/1.1\r\n"
                    + "Host: " + uri.getHost() + ':' + uri.getPort() + "\r\n"
                    + "Content-Type: application/json\r\n"
                    + "\r\n";
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            // 读响应：与 sendChunked 同口径，头齐后按 Content-Length 读满（keep-alive 自动补该头）
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] rb = new byte[4096];
            int headEnd = -1;
            int contentLength = -1;
            while (true) {
                int n = in.read(rb);
                if (n < 0) {
                    break;
                }
                buf.write(rb, 0, n);
                byte[] all = buf.toByteArray();
                if (headEnd < 0) {
                    String s = new String(all, StandardCharsets.ISO_8859_1);
                    headEnd = s.indexOf("\r\n\r\n");
                    if (headEnd >= 0) {
                        for (String line : s.substring(0, headEnd).split("\r\n")) {
                            if (line.toLowerCase().startsWith("content-length:")) {
                                contentLength = Integer.parseInt(
                                        line.substring(line.indexOf(':') + 1).trim());
                            }
                        }
                    }
                }
                if (headEnd >= 0 && (contentLength < 0 || all.length >= headEnd + 4 + contentLength)) {
                    break;
                }
            }
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** 手写 chunked 报文发 POST，返回完整响应文本（状态行+头+定长体读满即收） */
    private String sendChunked(String path, String token, byte[] body, int chunkSize) throws Exception {
        URI uri = URI.create(http.getRootUri());
        try (Socket socket = new Socket(uri.getHost(), uri.getPort())) {
            socket.setSoTimeout(15_000);
            OutputStream out = socket.getOutputStream();
            StringBuilder head = new StringBuilder("POST ").append(path).append(" HTTP/1.1\r\n")
                    .append("Host: ").append(uri.getHost()).append(':').append(uri.getPort()).append("\r\n")
                    .append("Content-Type: application/json\r\n")
                    .append("Transfer-Encoding: chunked\r\n");
            if (token != null) {
                head.append("Authorization: Bearer ").append(token).append("\r\n");
            }
            head.append("\r\n");
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            for (int off = 0; off < body.length; off += chunkSize) {
                int n = Math.min(chunkSize, body.length - off);
                out.write((Integer.toHexString(n) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                out.write(body, off, n);
                out.write("\r\n".getBytes(StandardCharsets.ISO_8859_1));
            }
            out.write("0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            // 读响应：头齐后按 Content-Length 读满定长体（keep-alive 下 Tomcat 自动补该头）
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] rb = new byte[4096];
            int headEnd = -1;
            int contentLength = -1;
            while (true) {
                int n = in.read(rb);
                if (n < 0) {
                    break;
                }
                buf.write(rb, 0, n);
                byte[] all = buf.toByteArray();
                if (headEnd < 0) {
                    String s = new String(all, StandardCharsets.ISO_8859_1);
                    headEnd = s.indexOf("\r\n\r\n");
                    if (headEnd >= 0) {
                        for (String line : s.substring(0, headEnd).split("\r\n")) {
                            if (line.toLowerCase().startsWith("content-length:")) {
                                contentLength = Integer.parseInt(
                                        line.substring(line.indexOf(':') + 1).trim());
                            }
                        }
                    }
                }
                if (headEnd >= 0 && (contentLength < 0 || all.length >= headEnd + 4 + contentLength)) {
                    break;
                }
            }
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
