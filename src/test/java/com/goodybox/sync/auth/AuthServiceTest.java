package com.goodybox.sync.auth;

import com.goodybox.sync.AbstractApiTest;
import com.goodybox.sync.common.ApiException;
import com.goodybox.sync.dal.dataobject.DeviceDO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * AuthService 直调补弱（bo 层死防御分支）：@NotBlank 在 controller 层已拦的
 * null 入参、非 Web 上下文 currentIp 空串、库不一致（用户行缺失）兜底。
 * 测试线程不在请求上下文内，直调即触发 currentIp 空串分支（审计行 ip=''）；
 * 库不一致用 jdbc 删用户行后直调（协议外兜底语义：登出静默、改密 403）。
 */
class AuthServiceTest extends AbstractApiTest {

    @Autowired
    private AuthService authService;

    @Autowired
    private JdbcTemplate jdbc;

    /** register 直调 null 用户名/密码：@NotBlank 前置死防御分支照常 400 */
    @Test
    void register_nullFields_directCallDeadDefense400() {
        ApiException nullName = catchThrowableOfType(
                () -> authService.register(null, "password123", "TEST-INVITE", "d"), ApiException.class);
        ApiException nullPwd = catchThrowableOfType(
                () -> authService.register("dave-null", null, "TEST-INVITE", "d"), ApiException.class);
        assertThat(nullName.getStatus()).isEqualTo(400);
        assertThat(nullPwd.getStatus()).isEqualTo(400);
        // 非请求上下文直调：审计旁路照常落行——null 用户名消毒为空串、合法用户名如实记录，ip 均空串
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = '' AND ip = '' AND result = 'BAD_REQUEST'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = 'dave-null' AND ip = '' AND result = 'BAD_REQUEST'",
                Integer.class)).isEqualTo(1);
    }

    /** login 直调 null 用户名/密码：统一 401 防枚举口径不因直调改变 */
    @Test
    void login_nullFields_directCallDeadDefense401() {
        ApiException nullName = catchThrowableOfType(
                () -> authService.login(null, "password123", "d"), ApiException.class);
        ApiException nullPwd = catchThrowableOfType(
                () -> authService.login("ghost-user", null, "d"), ApiException.class);
        assertThat(nullName.getStatus()).isEqualTo(401);
        assertThat(nullPwd.getStatus()).isEqualTo(401);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE ip = '' AND result = 'WRONG_PASSWORD'",
                Integer.class)).isEqualTo(2);
    }

    /** 非 Web 上下文 currentIp：脱离请求直调（定时/维护脚本场景）审计 ip 落空串 */
    @Test
    void directCallOutsideWebRequest_logsEmptyIp() {
        catchThrowableOfType(() -> authService.login("ghost-ip", "whatever", "d"), ApiException.class);
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT username, ip FROM login_logs WHERE username = 'ghost-ip'");
        assertThat(row.get("username")).isEqualTo("ghost-ip");
        assertThat((String) row.get("ip")).isEmpty();
    }

    /** 库不一致兜底 · 登出：用户行被删后直调 logout 静默成功，审计记空串用户名 */
    @Test
    void logout_userRowMissing_fallsBackToEmptyUsername() {
        String token = register("gone-user", "pc");
        DeviceDO device = authService.findDeviceByToken(token);
        assertThat(device).isNotNull();
        jdbc.update("DELETE FROM users WHERE username = 'gone-user'");
        assertThatCode(() -> authService.logout(device)).doesNotThrowAnyException();
        // 设备行照删（登出主流程不受影响），审计 username 补全失败落空串
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM devices WHERE id = " + device.getId(), Integer.class)).isZero();
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT username, ip, result FROM login_logs WHERE result = 'LOGOUT'");
        assertThat(row.get("username")).isEqualTo("");
        assertThat((String) row.get("ip")).isEmpty();
    }

    /** 库不一致兜底 · 改密：用户行被删后直调 changePassword 落 403 旧密码错误 */
    @Test
    void changePassword_userRowMissing_fallsBackToForbidden() {
        String token = register("gone-chpwd", "pc");
        DeviceDO device = authService.findDeviceByToken(token);
        jdbc.update("DELETE FROM users WHERE username = 'gone-chpwd'");
        ApiException e = catchThrowableOfType(
                () -> authService.changePassword(device, "password123", "newpassword456"), ApiException.class);
        assertThat(e.getStatus()).isEqualTo(403);
        assertThat(e.getMessage()).isEqualTo("旧密码错误");
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT username, ip, result FROM login_logs WHERE result = 'OLD_PASSWORD_WRONG'");
        assertThat(row.get("username")).isEqualTo("");
    }

    /** 显式 null 邀请码（JSON null，区别于缺字段默认空串）：未过邀请码门槛 403 */
    @Test
    void register_explicitNullInvite_403() {
        Map<String, Object> body = new HashMap<>();
        body.put("username", "nullfield");
        body.put("password", "password123");
        body.put("invite", null);
        assertThat(api("POST", "/api/v1/auth/register", null, body).getStatusCode().value()).isEqualTo(403);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_logs WHERE username = 'nullfield' AND result = 'INVITE_WRONG'",
                Integer.class)).isEqualTo(1);
    }

    /** 显式 null deviceName：注册成功，设备名走默认"未命名设备" */
    @Test
    void register_explicitNullDeviceName_fallsBackToDefault() {
        Map<String, Object> body = new HashMap<>();
        body.put("username", "nulldev");
        body.put("password", "password123");
        body.put("invite", "TEST-INVITE");
        body.put("deviceName", null);
        assertThat(api("POST", "/api/v1/auth/register", null, body).getStatusCode().value()).isEqualTo(200);
        Map<String, Object> device = jdbc.queryForMap(
                "SELECT d.name FROM devices d JOIN users u ON d.user_id = u.id WHERE u.username = 'nulldev'");
        assertThat(device.get("name")).isEqualTo("未命名设备");
    }
}
