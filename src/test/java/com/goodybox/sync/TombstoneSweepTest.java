package com.goodybox.sync;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.goodybox.sync.dal.mapper.SyncItemMapper;
import com.goodybox.sync.sync.SyncService;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 墓碑清扫语义：keepDays=0 时 cutoff=now，严格小于清除既有墓碑；
 * 活条目不受影响（协议 §4.1：墓碑保留期后物理清除）。
 * 另加硬底线条：keepDays 被误配成 0/负数时 cutoff 不得晚于 now-1 天（否则一次
 * 清扫会清空全部墓碑，对端未拉取的删除永久丢失），并打 warn 留痕。
 */
class TombstoneSweepTest extends AbstractApiTest {

    @Autowired
    private SyncService syncService;

    @Autowired
    private SyncItemMapper itemMapper;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void sweep_removesExpiredTombstones_keepsLive() {
        String t = register("sweeper", "d");
        // 一条墓碑 + 一条活条目（updated_at 都是过去值）
        org.springframework.http.ResponseEntity<Map> r = api("POST", "/api/v1/sync/push", t, Map.of(
                "items", java.util.List.of(
                        todoItem("tomb00001", Map.of("deleted", true)),
                        todoItem("live00002", null))));
        assertThat(r.getStatusCode().value()).isEqualTo(200);

        // userId 查库（H2 自增不随清表归零，禁止硬编码）
        Long userId = jdbc.queryForObject(
                "SELECT id FROM users WHERE username = 'sweeper'", Long.class);
        int removed = syncService.sweepTombstones(userId, System.currentTimeMillis(), 0);
        assertThat(removed).isEqualTo(1);

        var remaining = itemMapper.selectList(com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<com.goodybox.sync.dal.dataobject.SyncItemDO>lambdaQuery()
                .eq(com.goodybox.sync.dal.dataobject.SyncItemDO::getUserId, userId));
        assertThat(remaining).hasSize(1);
        assertThat(remaining.get(0).getUuid()).isEqualTo("live00002");
    }

    /** 捕获 SyncService 日志（logback ListAppender，取用完即摘） */
    private java.util.List<ILoggingEvent> sweepLogs(java.util.function.IntSupplier action) {
        Logger logger = (Logger) LoggerFactory.getLogger(SyncService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.getAsInt();
            return appender.list;
        } finally {
            logger.detachAppender(appender);
        }
    }

    /**
     * 硬底线：keepDays=0 / 负数（绕过配置校验的直调路径）按 1 天保留——
     * 刚落的墓碑一个都不删，并打 warn；超期 1 天后才清除（证明底线不是"永不删"）。
     */
    @Test
    void sweep_zeroOrNegativeKeepDays_floorsToOneDayAndWarns() {
        String t = register("flooruser", "d");
        long now = System.currentTimeMillis();
        // 刚落的墓碑：updated_at=now（deleted=true）
        assertThat(api("POST", "/api/v1/sync/push", t, Map.of(
                "items", java.util.List.of(
                        todoItem("fresh00001", Map.of("deleted", true, "updated_at", now)))))
                .getStatusCode().value()).isEqualTo(200);
        Long userId = jdbc.queryForObject(
                "SELECT id FROM users WHERE username = 'flooruser'", Long.class);

        // keepDays=0：cutoff 被兜到 now-1 天 → 刚落的墓碑保留，且 warn 留痕
        java.util.List<ILoggingEvent> zeroLogs = sweepLogs(
                () -> syncService.sweepTombstones(userId, now, 0));
        assertThat(zeroLogs).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.WARN);
            assertThat(e.getFormattedMessage()).contains("tombstone_sweep_floor", "keepDays=0");
        });

        // keepDays=-30（会让 cutoff 落在未来，破坏力更大）：同样被兜到 1 天，不删
        assertThat(sweepLogs(() -> syncService.sweepTombstones(userId, now, -30)))
                .anySatisfy(e -> assertThat(e.getLevel()).isEqualTo(Level.WARN));
        assertThat(countItems(userId)).isEqualTo(1);

        // 正常值 keepDays=1 不清当天墓碑（底线与正常路径口径一致）
        assertThat(syncService.sweepTombstones(userId, now, 1)).isZero();
        assertThat(countItems(userId)).isEqualTo(1);

        // 超过保留期（now+1 天后再扫）才清除：底线是"延后"而不是"禁用"
        assertThat(syncService.sweepTombstones(userId, now + 86_400_000L + 1, 0)).isEqualTo(1);
        assertThat(countItems(userId)).isZero();
    }

    private int countItems(Long userId) {
        return itemMapper.selectList(com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<com.goodybox.sync.dal.dataobject.SyncItemDO>lambdaQuery()
                .eq(com.goodybox.sync.dal.dataobject.SyncItemDO::getUserId, userId)).size();
    }
}
