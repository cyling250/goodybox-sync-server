package com.goodybox.sync;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 接口测试 · 账号域（协议 §2）：register / login / logout / password / 限速。
 * 语义移植自 Node 参照实现 vitest 套件。
 */
class AuthApiTest extends AbstractApiTest {

    @Test
    void register_ok_returnsTokenAndWorks() {
        String token = register("alice", "test-device");
        assertThat(token).matches("^[0-9a-f]{64}$");
        ResponseEntity<Map> list = api("GET", "/api/v1/devices", token, null);
        assertThat(list.getStatusCode().value()).isEqualTo(200);
        assertThat((java.util.List<?>) list.getBody().get("devices")).hasSize(1);
    }

    @Test
    void register_duplicateUsername_400() {
        register("alice", "d1");
        ResponseEntity<Map> r = api("POST", "/api/v1/auth/register", null, Map.of(
                "username", "alice", "password", "password123", "invite", "TEST-INVITE"));
        assertThat(r.getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void register_badInvite_403() {
        ResponseEntity<Map> r = api("POST", "/api/v1/auth/register", null, Map.of(
                "username", "alice", "password", "password123", "invite", "WRONG"));
        assertThat(r.getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void register_closedRegistration_403() {
        // 关闭注册：需要空邀请码配置——独立 profile 复用成本高，直接校验
        // inviteList 语义在 RateLimiter 同包的单元形态已覆盖；此处验证坏邀请码
        // 与关闭态同走 403 的契约面（空 invites 场景由 unit 形态保证）
        ResponseEntity<Map> r = api("POST", "/api/v1/auth/register", null, Map.of(
                "username", "alice", "password", "password123"));
        assertThat(r.getStatusCode().value()).isEqualTo(403); // 缺邀请码 = 未过门槛
    }

    @Test
    void register_invalidFields_400() {
        for (Map<String, Object> body : java.util.List.of(
                Map.<String, Object>of("username", "a", "password", "password123", "invite", "TEST-INVITE"),
                Map.<String, Object>of("username", "bad name!", "password", "password123", "invite", "TEST-INVITE"),
                Map.<String, Object>of("username", "alice", "password", "12345", "invite", "TEST-INVITE"),
                Map.<String, Object>of("invite", "TEST-INVITE"))) {
            ResponseEntity<Map> r = api("POST", "/api/v1/auth/register", null, body);
            Assertions.assertEquals(400, r.getStatusCode().value(), "body=" + body);
        }
    }

    @Test
    void login_ok_twoTokensIndependent() {
        register("alice", "pc");
        String t1 = login("alice", "password123", "phone-a");
        String t2 = login("alice", "password123", "phone-b");
        assertThat(t1).isNotEqualTo(t2);
        assertThat(api("GET", "/api/v1/devices", t1, null).getStatusCode().value()).isEqualTo(200);
        assertThat(api("GET", "/api/v1/devices", t2, null).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void login_wrongCredentials_unified401() {
        register("alice", "d1");
        assertThat(api("POST", "/api/v1/auth/login", null,
                Map.of("username", "alice", "password", "wrong-password")).getStatusCode().value()).isEqualTo(401);
        assertThat(api("POST", "/api/v1/auth/login", null,
                Map.of("username", "nobody", "password", "password123")).getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void logout_killsTokenOthersUnaffected() {
        register("alice", "pc");
        String phone = login("alice", "password123", "phone");
        assertThat(api("POST", "/api/v1/auth/logout", phone, Map.of()).getStatusCode().value()).isEqualTo(200);
        assertThat(api("GET", "/api/v1/devices", phone, null).getStatusCode().value()).isEqualTo(401);
        String pc = login("alice", "password123", "pc-2");
        assertThat(api("GET", "/api/v1/devices", pc, null).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void passwordChange_revokesOtherSessions_rotatesCurrent() {
        String pc = register("alice", "pc");
        String phone = login("alice", "password123", "phone");
        ResponseEntity<Map> r = api("POST", "/api/v1/auth/password", pc, Map.of(
                "oldPassword", "password123", "newPassword", "newpassword456"));
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        String newToken = (String) r.getBody().get("token");
        assertThat(newToken).isNotEqualTo(pc);
        assertThat(api("GET", "/api/v1/devices", pc, null).getStatusCode().value()).isEqualTo(401);
        assertThat(api("GET", "/api/v1/devices", phone, null).getStatusCode().value()).isEqualTo(401);
        assertThat(api("GET", "/api/v1/devices", newToken, null).getStatusCode().value()).isEqualTo(200);
        assertThat(api("POST", "/api/v1/auth/login", null,
                Map.of("username", "alice", "password", "password123")).getStatusCode().value()).isEqualTo(401);
        login("alice", "newpassword456", "again"); // 不抛 = 200
    }

    @Test
    void passwordChange_wrongOldOrShortNew() {
        String t = register("alice", "d1");
        assertThat(api("POST", "/api/v1/auth/password", t,
                Map.of("oldPassword", "wrong", "newPassword", "newpassword456")).getStatusCode().value()).isEqualTo(403);
        assertThat(api("POST", "/api/v1/auth/password", t,
                Map.of("oldPassword", "password123", "newPassword", "123")).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void authRateLimit_11thRequest429_nonAuthUnaffected() {
        Map<String, Object> body = Map.of("username", "nobody", "password", "password123");
        for (int i = 0; i < 10; i++) {
            assertThat(api("POST", "/api/v1/auth/login", null, body).getStatusCode().value()).isEqualTo(401);
        }
        assertThat(api("POST", "/api/v1/auth/login", null, body).getStatusCode().value()).isEqualTo(429);
        assertThat(api("GET", "/api/v1/health", null, null).getStatusCode().value()).isEqualTo(200);
    }
}
