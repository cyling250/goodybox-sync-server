package com.goodybox.sync.auth;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.goodybox.sync.AbstractApiTest;
import com.goodybox.sync.dal.mapper.DeviceMapper;
import com.goodybox.sync.dal.mapper.UserMapper;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 已吊销设备行清扫（AuthService.sweepRevokedDevices，挂在 SyncService 定时清扫同拍）。
 *
 * <p>设计要点：devices 表没有 revoked_at 列，吊销时把 last_seen 钉成吊销时刻
 * （吊销后 token 失效、不再有 last_seen 推进），清扫判据即
 * {@code revoked=1 AND last_seen < now-90天}，与登录日志同 90 天口径。
 * 覆盖：①吊销即记时 ②超期吊销行被删 ③未超期吊销行保留 ④未吊销但很久没动静的活跃行保留。
 */
class RevokedDeviceSweepTest extends AbstractApiTest {

    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    @Autowired
    private AuthService authService;

    @Autowired
    private JdbcTemplate jdbc;

    /** 登录第二台设备，返回 [deviceId, token] */
    private Object[] loginDevice(String username, String deviceName) {
        ResponseEntity<Map> login = api("POST", "/api/v1/auth/login", null, Map.of(
                "username", username, "password", "password123", "deviceName", deviceName));
        assertThat(login.getStatusCode().value()).isEqualTo(200);
        return new Object[]{
                ((Number) login.getBody().get("deviceId")).longValue(),
                (String) login.getBody().get("token")};
    }

    private int deviceRows(long id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM devices WHERE id = " + id, Integer.class);
    }

    /** 吊销即把 last_seen 钉成吊销时刻：否则无法按保留期判定，只能靠 created_at 误伤 */
    @Test
    void revoke_pinsLastSeenToRevocationTime() {
        String pc = register("pinuser", "pc");
        Object[] phone = loginDevice("pinuser", "phone");
        long phoneId = (Long) phone[0];

        long before = System.currentTimeMillis();
        assertThat(api("DELETE", "/api/v1/devices/" + phoneId, pc, null).getStatusCode().value())
                .isEqualTo(200);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT revoked, last_seen FROM devices WHERE id = " + phoneId);
        assertThat(((Number) row.get("revoked")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("last_seen")).longValue()).isGreaterThanOrEqualTo(before);
    }

    /** 超期吊销行被物理删除；未超期的吊销行、久未活动的未吊销行都不受影响 */
    @Test
    void sweep_deletesExpiredRevoked_keepsFreshAndActive() {
        String pc = register("sweepuser", "pc");
        long pcId = jdbc.queryForObject(
                "SELECT id FROM devices WHERE name = 'pc' AND user_id = "
                        + "(SELECT id FROM users WHERE username = 'sweepuser')", Long.class);
        Object[] phone = loginDevice("sweepuser", "phone");
        Object[] tablet = loginDevice("sweepuser", "tablet");
        long phoneId = (Long) phone[0];
        long tabletId = (Long) tablet[0];

        // phone：吊销后伪造 91 天前的吊销时刻 → 应被清
        assertThat(api("DELETE", "/api/v1/devices/" + phoneId, pc, null).getStatusCode().value())
                .isEqualTo(200);
        jdbc.update("UPDATE devices SET last_seen = ? WHERE id = ?",
                System.currentTimeMillis() - 91 * DAY_MS, phoneId);
        // tablet：吊销但仅 1 天前（未超 90 天）→ 应保留
        assertThat(api("DELETE", "/api/v1/devices/" + tabletId, pc, null).getStatusCode().value())
                .isEqualTo(200);
        jdbc.update("UPDATE devices SET last_seen = ? WHERE id = ?",
                System.currentTimeMillis() - 1 * DAY_MS, tabletId);
        // pc：未吊销、但 200 天没动静（久未活跃）→ 不得删（令牌仍有效）
        jdbc.update("UPDATE devices SET last_seen = ? WHERE id = ?",
                System.currentTimeMillis() - 200 * DAY_MS, pcId);

        authService.sweepRevokedDevices();

        assertThat(deviceRows(phoneId)).isZero();
        assertThat(deviceRows(tabletId)).isEqualTo(1);
        assertThat(deviceRows(pcId)).isEqualTo(1);
        // 未吊销设备仍在册（列表可查），吊销的那台已从列表消失
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM devices WHERE revoked = 0", Integer.class)).isEqualTo(1);
    }

    /** 恰在保留期内的吊销行不被误删（边界：89 天） */
    @Test
    void sweep_keepsRevokedWithinRetention() {
        String pc = register("keepuser", "pc");
        Object[] phone = loginDevice("keepuser", "phone");
        long phoneId = (Long) phone[0];
        api("DELETE", "/api/v1/devices/" + phoneId, pc, null);
        jdbc.update("UPDATE devices SET last_seen = ? WHERE id = ?",
                System.currentTimeMillis() - 89 * DAY_MS, phoneId);

        authService.sweepRevokedDevices();

        assertThat(deviceRows(phoneId)).isEqualTo(1);
    }

    /** 旁路语义：mapper 抛异常时只 warn 不外抛（不能影响同步与登录主流程） */
    @Test
    void sweep_mapperFailure_swallowedAsWarn() {
        DeviceMapper failing = mock(DeviceMapper.class);
        when(failing.delete(any())).thenThrow(new RuntimeException("db down"));
        AuthService service = new AuthService(mock(UserMapper.class), failing,
                new com.goodybox.sync.config.AppProperties(), mock(LoginLogService.class));

        Logger logger = (Logger) LoggerFactory.getLogger(AuthService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThatCode(service::sweepRevokedDevices).doesNotThrowAnyException();
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.WARN);
            assertThat(e.getFormattedMessage()).contains("吊销", "旁路");
        });
    }
}
