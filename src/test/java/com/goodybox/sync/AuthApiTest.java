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
        // 注意：本用例走的是"邀请码错误"路径（缺 invite → 403"邀请码错误"），
        // 不是空白名单的"注册已关闭"路径——后者由 ClosedRegistrationTest
        // （properties 置空 app.invites 的独立上下文）覆盖
        ResponseEntity<Map> r = api("POST", "/api/v1/auth/register", null, Map.of(
                "username", "alice", "password", "password123"));
        assertThat(r.getStatusCode().value()).isEqualTo(403); // 缺 invite = 未过邀请码门槛（邀请码错误路径）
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
    void register_deviceNameOver64Truncated_blankOrMissingFallsBackToDefault() {
        // >64 字符：注册成功但设备名截断到 64（issueDevice 按字符串长度 substring）
        ResponseEntity<Map> longReg = api("POST", "/api/v1/auth/register", null, Map.of(
                "username", "alice", "password", "password123", "invite", "TEST-INVITE",
                "deviceName", "x".repeat(80)));
        assertThat(longReg.getStatusCode().value()).isEqualTo(200);
        String longToken = (String) longReg.getBody().get("token");
        java.util.List<?> longDevices = (java.util.List<?>) api("GET", "/api/v1/devices", longToken, null)
                .getBody().get("devices");
        assertThat(((Map<?, ?>) longDevices.get(0)).get("name")).isEqualTo("x".repeat(64));

        // 纯空白名 → 默认"未命名设备"（issueDevice：trim 后为空落默认名）
        ResponseEntity<Map> blankReg = api("POST", "/api/v1/auth/register", null, Map.of(
                "username", "bob", "password", "password123", "invite", "TEST-INVITE", "deviceName", "   "));
        assertThat(blankReg.getStatusCode().value()).isEqualTo(200);
        String blankToken = (String) blankReg.getBody().get("token");
        java.util.List<?> blankDevices = (java.util.List<?>) api("GET", "/api/v1/devices", blankToken, null)
                .getBody().get("devices");
        assertThat(((Map<?, ?>) blankDevices.get(0)).get("name")).isEqualTo("未命名设备");

        // 缺 deviceName 字段 → DTO 默认空串，同样落"未命名设备"
        Map<String, Object> noName = new java.util.HashMap<>();
        noName.put("username", "carol");
        noName.put("password", "password123");
        noName.put("invite", "TEST-INVITE");
        ResponseEntity<Map> noNameReg = api("POST", "/api/v1/auth/register", null, noName);
        assertThat(noNameReg.getStatusCode().value()).isEqualTo(200);
        String noNameToken = (String) noNameReg.getBody().get("token");
        java.util.List<?> noNameDevices = (java.util.List<?>) api("GET", "/api/v1/devices", noNameToken, null)
                .getBody().get("devices");
        assertThat(((Map<?, ?>) noNameDevices.get(0)).get("name")).isEqualTo("未命名设备");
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

    /**
     * 直传 java.net.URI 的 POST 口径：String 路径会被 RestTemplate 模板展开重编码，
     * 无法保证线上字节形态；URI 直传保真 %xx / ;xxx 原样到达服务端（限速绕过用例专用）。
     */
    @SuppressWarnings("unchecked")
    private ResponseEntity<Map> postRaw(java.net.URI uri, Object body) {
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        return http.exchange(uri, org.springframework.http.HttpMethod.POST,
                new org.springframework.http.HttpEntity<>(body, headers), Map.class);
    }

    /** 百分号编码变体与明文路径同配额：l%6Fgin 解码后即 login，第 11 次同样 429（不可绕过） */
    @Test
    void authRateLimit_percentEncodedLoginVariant_cannotBypass() {
        Map<String, Object> body = Map.of("username", "nobody", "password", "password123");
        java.net.URI encoded = java.net.URI.create("/api/v1/auth/l%6Fgin");
        for (int i = 0; i < 10; i++) {
            assertThat(postRaw(encoded, body).getStatusCode().value()).isEqualTo(401);
        }
        assertThat(postRaw(encoded, body).getStatusCode().value()).isEqualTo(429);
        // 解码口径对齐不扩大限速面：非 auth 路径（health）依旧豁免
        assertThat(api("GET", "/api/v1/health", null, null).getStatusCode().value()).isEqualTo(200);
    }

    /** 分号参数变体与明文路径同配额：login;x=1 剥参数后即 login，第 11 次同样 429（不可绕过） */
    @Test
    void authRateLimit_matrixParamLoginVariant_cannotBypass() {
        Map<String, Object> body = Map.of("username", "nobody", "password", "password123");
        java.net.URI matrix = java.net.URI.create("/api/v1/auth/login;x=1");
        for (int i = 0; i < 10; i++) {
            assertThat(postRaw(matrix, body).getStatusCode().value()).isEqualTo(401);
        }
        assertThat(postRaw(matrix, body).getStatusCode().value()).isEqualTo(429);
        assertThat(api("GET", "/api/v1/health", null, null).getStatusCode().value()).isEqualTo(200);
    }
}
