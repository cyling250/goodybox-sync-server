package com.goodybox.sync;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HTTP 骨架契约（协议 §1）+ 长轮询唤醒（协议 v1.1 §4.5）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HttpContractAndLongPollTest extends AbstractApiTest {

    @Autowired
    private TestRestTemplate rawHttp;

    @Test
    void health_ok() {
        ResponseEntity<Map> r = api("GET", "/api/v1/health", null, null);
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(r.getBody().get("ok")).isEqualTo(true);
    }

    @Test
    void unknownEndpoint_404() {
        assertThat(api("GET", "/api/v1/nope", null, null).getStatusCode().value()).isEqualTo(404);
        assertThat(api("DELETE", "/api/v1/health", null, null).getStatusCode().value()).isEqualTo(405);
        // Spring 对方法不匹配返回 405（协议未列，属容器标准行为，客户端按非 2xx 处理）
    }

    @Test
    void badJson_400() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> r = rawHttp.exchange("/api/v1/auth/login", HttpMethod.POST,
                new HttpEntity<>("{not-json", headers), Map.class);
        assertThat(r.getStatusCode().value()).isEqualTo(400);
        assertThat((String) r.getBody().get("error")).contains("JSON");
    }

    @Test
    void bodyTooLarge_413() {
        String t = register("bigbody", "d");
        StringBuilder big = new StringBuilder("{\"items\":[");
        for (int i = 0; i < 300; i++) {
            if (i > 0) {
                big.append(',');
            }
            big.append("{\"uuid\":\"u").append(i).append("\",\"type\":\"todo\",\"date\":\"2026-12-09\",")
                    .append("\"title\":\"").append("x".repeat(2000)).append("\",\"desc\":\"\",\"text\":\"")
                    .append("y".repeat(2000)).append("\",\"done\":false,\"time\":\"\",\"remindMinutes\":-1,")
                    .append("\"deleted\":false,\"updated_at\":1000}");
        }
        big.append("]}");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(t);
        ResponseEntity<Map> r = rawHttp.exchange("/api/v1/sync/push", HttpMethod.POST,
                new HttpEntity<>(big.toString(), headers), Map.class);
        assertThat(r.getStatusCode().value()).isEqualTo(413);
    }

    @Test
    void pushRegister_storesAndOverwrites() {
        String t = register("alice", "d");
        assertThat(api("POST", "/api/v1/push/register", t, Map.of("honorToken", "honor-1"))
                .getBody()).isEqualTo(Map.of("ok", true));
        api("POST", "/api/v1/push/register", t, Map.of("honorToken", "honor-2"));
        assertThat(api("POST", "/api/v1/push/register", null, Map.of("honorToken", "x"))
                .getStatusCode().value()).isEqualTo(401);
        assertThat(api("POST", "/api/v1/push/register", t, Map.of("honorToken", ""))
                .getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void pushRegister_tokenOver4096_400() {
        // 协议 §4.4 上限边界：>4096 整条拒绝（400"honorToken 非法"），不截断落库
        String t = register("bigtoken", "d");
        ResponseEntity<Map> r = api("POST", "/api/v1/push/register", t,
                Map.of("honorToken", "x".repeat(4097)));
        assertThat(r.getStatusCode().value()).isEqualTo(400);
        assertThat(r.getBody().get("error")).isEqualTo("honorToken 非法");
    }

    @Test
    void longPoll_wakesOnPush_timesOutQuietly() throws Exception {
        String[] c = {"", ""};
        register("alice", "desktop");
        c[0] = login("alice", "password123", "desktop");
        c[1] = login("alice", "password123", "phone");

        // ① 无变更：超时后安静返回当前游标（0）
        long t0 = System.currentTimeMillis();
        ResponseEntity<Map> quiet = api("GET", "/api/v1/sync/wait?cursor=0", c[0], null);
        assertThat(quiet.getStatusCode().value()).isEqualTo(200);
        assertThat(((Number) quiet.getBody().get("cursor")).longValue()).isEqualTo(0);
        assertThat(System.currentTimeMillis() - t0).isGreaterThanOrEqualTo(1400); // 约 1.5s 挂起

        // ② 挂单期间手机 push → 立即唤醒且游标推进
        CompletableFuture<ResponseEntity<Map>> hanging = CompletableFuture.supplyAsync(
                () -> api("GET", "/api/v1/sync/wait?cursor=0", c[0], null));
        Thread.sleep(300); // 确保挂单已注册
        api("POST", "/api/v1/sync/push", c[1], Map.of("items", List.of(
                todoItem("wake00001", Map.of("updated_at", 1000L)))));
        ResponseEntity<Map> woken = hanging.get(5, TimeUnit.SECONDS);
        assertThat(woken.getStatusCode().value()).isEqualTo(200);
        assertThat(((Number) woken.getBody().get("cursor")).longValue()).isGreaterThanOrEqualTo(1);
    }
}
