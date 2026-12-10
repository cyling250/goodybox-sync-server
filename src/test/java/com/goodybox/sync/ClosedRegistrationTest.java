package com.goodybox.sync;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * "注册已关闭"防线（协议 §2，AuthService.register 空白名单分支）：
 * app.invites 为空时任何 invite 值（含缺省）一律 403"注册已关闭"，
 * 与"邀请码错误"文案区分；注册被拒后 users 零落库。
 * properties 覆盖 test profile 的 TEST-INVITE，独立上下文取证。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.invites=")
class ClosedRegistrationTest extends AbstractApiTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void register_emptyWhitelist_always403WithClosedMessage() {
        // 空白名单在 invite 校验之前拦截：带合法 invite / 任意 invite / 缺 invite 同文案
        for (Map<String, Object> body : List.of(
                Map.<String, Object>of("username", "alice", "password", "password123", "invite", "TEST-INVITE"),
                Map.<String, Object>of("username", "alice", "password", "password123", "invite", "anything"),
                Map.<String, Object>of("username", "alice", "password", "password123"))) {
            ResponseEntity<Map> r = api("POST", "/api/v1/auth/register", null, body);
            assertThat(r.getStatusCode().value()).as("body=%s", body).isEqualTo(403);
            assertThat(r.getBody().get("error")).isEqualTo("注册已关闭");
        }
    }

    @Test
    void register_closedRegistration_usersTableStaysEmpty() {
        api("POST", "/api/v1/auth/register", null, Map.of(
                "username", "alice", "password", "password123", "invite", "TEST-INVITE"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM devices", Integer.class)).isZero();
    }

    @Test
    void register_closedRegistration_recordsRegClosedRow() {
        // 登录日志同步留痕：空白名单拒绝 → REG_CLOSED 行（设计 §3.1）
        api("POST", "/api/v1/auth/register", null, Map.of(
                "username", "alice", "password", "password123", "invite", "TEST-INVITE"));
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = 'alice' AND result = 'REG_CLOSED'",
                Integer.class)).isEqualTo(1);
    }
}
