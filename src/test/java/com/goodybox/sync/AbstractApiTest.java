package com.goodybox.sync;

import com.goodybox.sync.common.RateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.http.HttpMessageConverters;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;

/**
 * API 集成测试基座：随机端口 + H2 内存库（test profile，隔离数据）。
 * 每用例前清限速窗口（限速是进程级状态）。
 * TestRestTemplate 换 Apache HttpClient5 工厂：JDK HttpURLConnection 对
 * 流式 POST 的 401 响应会抛 "cannot retry due to server authentication"。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public abstract class AbstractApiTest {

    @org.springframework.boot.test.context.TestConfiguration
    static class HttpClientConfig {
        @Bean
        RestTemplateBuilder restTemplateBuilder(HttpMessageConverters converters) {
            return new RestTemplateBuilder()
                    .requestFactory(() -> new HttpComponentsClientHttpRequestFactory())
                    .messageConverters(converters.getConverters());
        }
    }

    @Autowired
    protected TestRestTemplate http;

    @Autowired
    private RateLimiter rateLimiter;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @BeforeEach
    void resetState() {
        // H2 内存库随上下文缓存跨类共享：每用例清表保证隔离（上下文重建太慢）
        rateLimiter.reset();
        jdbc.execute("DELETE FROM push_tokens");
        jdbc.execute("DELETE FROM sync_items");
        jdbc.execute("DELETE FROM devices");
        jdbc.execute("DELETE FROM users");
        jdbc.execute("DELETE FROM login_logs");
    }

    protected ResponseEntity<Map> api(String method, String path, String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return http.exchange(path, HttpMethod.valueOf(method),
                body == null ? new HttpEntity<>(headers) : new HttpEntity<>(body, headers),
                Map.class);
    }

    @SuppressWarnings("unchecked")
    protected String register(String username, String deviceName) {
        ResponseEntity<Map> r = api("POST", "/api/v1/auth/register", null, Map.of(
                "username", username,
                "password", "password123",
                "invite", "TEST-INVITE",
                "deviceName", deviceName));
        if (r.getStatusCode().value() != 200) {
            throw new IllegalStateException("register failed: " + r.getStatusCode() + " " + r.getBody());
        }
        return (String) r.getBody().get("token");
    }

    @SuppressWarnings("unchecked")
    protected String login(String username, String password, String deviceName) {
        ResponseEntity<Map> r = api("POST", "/api/v1/auth/login", null, Map.of(
                "username", username,
                "password", password,
                "deviceName", deviceName));
        if (r.getStatusCode().value() != 200) {
            throw new IllegalStateException("login failed: " + r.getStatusCode() + " " + r.getBody());
        }
        return (String) r.getBody().get("token");
    }

    /** 协议 §3 条目构造（updated_at 默认 1000） */
    protected Map<String, Object> todoItem(String uuid, Map<String, Object> over) {
        Map<String, Object> it = new java.util.HashMap<>();
        it.put("uuid", uuid);
        it.put("type", "todo");
        it.put("date", "2026-12-09");
        it.put("title", "");
        it.put("desc", "");
        it.put("text", "t-" + uuid);
        it.put("done", false);
        it.put("time", "");
        it.put("remindMinutes", -1);
        it.put("deleted", false);
        it.put("updated_at", 1000L);
        if (over != null) {
            it.putAll(over);
        }
        return it;
    }
}
