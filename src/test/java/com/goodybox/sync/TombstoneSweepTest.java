package com.goodybox.sync;

import com.goodybox.sync.dal.mapper.SyncItemMapper;
import com.goodybox.sync.sync.SyncService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 墓碑清扫语义：keepDays=0 时 cutoff=now，严格小于清除既有墓碑；
 * 活条目不受影响（协议 §4.1：墓碑保留期后物理清除）。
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
}
