package com.goodybox.sync;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 接口测试 · 设备管理（协议 §2）：GET /devices 与 DELETE /devices/{id}。
 */
class DeviceApiTest extends AbstractApiTest {

    @Test
    void listDevices_allInOrder() {
        register("alice", "我的台式机");
        String phone = login("alice", "password123", "荣耀手机");
        ResponseEntity<Map> r = api("GET", "/api/v1/devices", phone, null);
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        java.util.List<?> devices = (java.util.List<?>) r.getBody().get("devices");
        assertThat(devices).hasSize(2);
        assertThat(((Map<?, ?>) devices.get(0)).get("name")).isEqualTo("我的台式机");
        assertThat(((Map<?, ?>) devices.get(1)).get("name")).isEqualTo("荣耀手机");
    }

    @Test
    void devices_requiresAuth() {
        assertThat(api("GET", "/api/v1/devices", null, null).getStatusCode().value()).isEqualTo(401);
        // 伪造 token 契约：401 且 body 精确等于统一文案（协议 §1，客户端弹窗匹配依赖）
        ResponseEntity<Map> forged =
                api("GET", "/api/v1/devices", "deadbeef", null);
        assertThat(forged.getStatusCode().value()).isEqualTo(401);
        assertThat(forged.getBody()).isEqualTo(Map.of("error", "登录已失效，请重新登录"));
    }

    @Test
    void revoke_killsTargetKeepsSelf() {
        String pc = register("alice", "pc");
        ResponseEntity<Map> login = api("POST", "/api/v1/auth/login", null, Map.of(
                "username", "alice", "password", "password123", "deviceName", "phone"));
        Long phoneId = ((Number) login.getBody().get("deviceId")).longValue();
        String phone = (String) login.getBody().get("token");

        assertThat(api("DELETE", "/api/v1/devices/" + phoneId, pc, null).getStatusCode().value()).isEqualTo(200);
        assertThat(api("GET", "/api/v1/devices", phone, null).getStatusCode().value()).isEqualTo(401);
        java.util.List<?> devices = (java.util.List<?>) api("GET", "/api/v1/devices", pc, null).getBody().get("devices");
        assertThat(devices).hasSize(1);
    }

    @Test
    void revoke_otherUsersDevice_unknown404() {
        String alice = register("alice", "d1");
        String mallory = register("mallory", "d2");
        @SuppressWarnings("unchecked")
        java.util.List<Map<String, Object>> malloryDevices =
                (java.util.List<Map<String, Object>>) api("GET", "/api/v1/devices", mallory, null)
                        .getBody().get("devices");
        Long malloryId = ((Number) malloryDevices.get(0).get("id")).longValue();
        assertThat(api("DELETE", "/api/v1/devices/" + malloryId, alice, null).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void revoke_twice_second404() {
        String pc = register("alice", "pc");
        ResponseEntity<Map> login = api("POST", "/api/v1/auth/login", null, Map.of(
                "username", "alice", "password", "password123", "deviceName", "phone"));
        Long phoneId = ((Number) login.getBody().get("deviceId")).longValue();
        assertThat(api("DELETE", "/api/v1/devices/" + phoneId, pc, null).getStatusCode().value()).isEqualTo(200);
        assertThat(api("DELETE", "/api/v1/devices/" + phoneId, pc, null).getStatusCode().value()).isEqualTo(404);
    }
}
