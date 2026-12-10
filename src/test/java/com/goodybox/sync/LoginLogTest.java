package com.goodybox.sync;

import com.goodybox.sync.auth.LoginLogService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 登录日志（设计 §3.1：一张表的最小审计）：四端点埋点 + 限速拒绝 + 90 天清扫。
 * 断言只看 login_logs 落行与既有响应行为不变，埋点本身旁路不改变流程。
 */
class LoginLogTest extends AbstractApiTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private LoginLogService loginLogService;

    @Test
    void loginSuccess_recordsSuccessRowWithUsernameAndIp() {
        register("alice", "d1");
        login("alice", "password123", "d2");
        // 注册 + 登录各记一条 SUCCESS，取最新一条（登录）核对 username/ip
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT username, ip, result FROM login_logs ORDER BY id DESC LIMIT 1");
        assertThat(row.get("username")).isEqualTo("alice");
        assertThat(row.get("result")).isEqualTo("SUCCESS");
        assertThat((String) row.get("ip")).isNotEmpty();
    }

    @Test
    void loginWrongPassword_recordsRowsAndKeepsUnified401() {
        register("alice", "d1");
        ResponseEntity<Map> wrongPwd = api("POST", "/api/v1/auth/login", null,
                Map.of("username", "alice", "password", "wrong-password"));
        ResponseEntity<Map> noUser = api("POST", "/api/v1/auth/login", null,
                Map.of("username", "nobody", "password", "password123"));
        // 401 文案口径不变（不区分账号不存在）
        assertThat(wrongPwd.getStatusCode().value()).isEqualTo(401);
        assertThat(noUser.getStatusCode().value()).isEqualTo(401);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE result = 'WRONG_PASSWORD'", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = 'nobody' AND result = 'WRONG_PASSWORD'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void registerFailures_recordInviteWrongAndBadRequestRows() {
        ResponseEntity<Map> badInvite = api("POST", "/api/v1/auth/register", null, Map.of(
                "username", "alice", "password", "password123", "invite", "WRONG"));
        ResponseEntity<Map> badName = api("POST", "/api/v1/auth/register", null, Map.of(
                "username", "bad name!", "password", "password123", "invite", "TEST-INVITE"));
        assertThat(badInvite.getStatusCode().value()).isEqualTo(403);
        assertThat(badName.getStatusCode().value()).isEqualTo(400);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = 'alice' AND result = 'INVITE_WRONG'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = 'bad name!' AND result = 'BAD_REQUEST'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void rateLimited429_recordsRateLimitedRow() {
        // 触发方式同 AuthApiTest：同 IP 第 11 次 /auth/* 请求吃 429
        Map<String, Object> body = Map.of("username", "nobody", "password", "password123");
        for (int i = 0; i < 10; i++) {
            api("POST", "/api/v1/auth/login", null, body);
        }
        ResponseEntity<Map> r = api("POST", "/api/v1/auth/login", null, body);
        assertThat(r.getStatusCode().value()).isEqualTo(429);
        // 行数不精确断言：TestRestTemplate 底层 HttpClient5 在回环连发下偶发同请求
        // 透明重传（见 AbstractApiTest 传输怪癖注释），每次命中过滤都会如实留一行；
        // 用例关注点是 429 拒绝留痕语义（username 空串 + ip 非空），非行数
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE result = 'RATE_LIMITED'", Integer.class))
                .isGreaterThanOrEqualTo(1);
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT username, ip FROM login_logs WHERE result = 'RATE_LIMITED' ORDER BY id DESC LIMIT 1");
        assertThat(row.get("username")).isEqualTo("");
        assertThat((String) row.get("ip")).isNotEmpty();
    }

    @Test
    void logout_recordsLogoutRowWithUsernameFromUserTable() {
        String t = register("alice", "pc");
        assertThat(api("POST", "/api/v1/auth/logout", t, Map.of()).getStatusCode().value()).isEqualTo(200);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = 'alice' AND result = 'LOGOUT'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void passwordChange_recordsOldPasswordWrongAndSuccess() {
        String t = register("alice", "d1");
        ResponseEntity<Map> wrongOld = api("POST", "/api/v1/auth/password", t, Map.of(
                "oldPassword", "wrong", "newPassword", "newpassword456"));
        ResponseEntity<Map> ok = api("POST", "/api/v1/auth/password", t, Map.of(
                "oldPassword", "password123", "newPassword", "newpassword456"));
        assertThat(wrongOld.getStatusCode().value()).isEqualTo(403);
        assertThat(ok.getStatusCode().value()).isEqualTo(200);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = 'alice' AND result = 'OLD_PASSWORD_WRONG'",
                Integer.class)).isEqualTo(1);
        // SUCCESS 两条：注册 + 改密（业务事务回滚不影响审计行，REQUIRES_NEW）
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = 'alice' AND result = 'SUCCESS'",
                Integer.class)).isEqualTo(2);
    }

    @Test
    void sweepLoginLogs_removesOlderThan90Days_keepsRecent() {
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO login_logs (username, ip, result, created_at) VALUES ('old', '1.2.3.4', 'SUCCESS', ?)",
                now - 91L * 24 * 60 * 60 * 1000);
        jdbc.update("INSERT INTO login_logs (username, ip, result, created_at) VALUES ('new', '1.2.3.4', 'SUCCESS', ?)",
                now);
        loginLogService.sweepLoginLogs();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = 'old'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = 'new'", Integer.class)).isEqualTo(1);
    }
}
