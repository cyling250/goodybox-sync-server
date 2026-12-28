package com.goodybox.sync;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 接口测试 · 同步域（协议 §4 全语义）：pull/push LWW、游标增量、分页、
 * 时钟收编、墓碑、多用户隔离、参数校验、双客户端对拍。
 */
class SyncApiTest extends AbstractApiTest {

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private String[] twoClients(String user) {
        register(user, "desktop");
        String desktop = login(user, "password123", "desktop");
        String phone = login(user, "password123", "phone");
        return new String[]{desktop, phone};
    }

    @SuppressWarnings("unchecked")
    private ResponseEntity<Map> push(String token, List<Map<String, Object>> items) {
        return api("POST", "/api/v1/sync/push", token, Map.of("items", items));
    }

    @SuppressWarnings("unchecked")
    private ResponseEntity<Map> pull(String token, long cursor) {
        return api("GET", "/api/v1/sync/pull?cursor=" + cursor, token, null);
    }

    @Test
    void push_newItemsAllApplied() {
        String t = register("alice", "d");
        ResponseEntity<Map> r = push(t, List.of(todoItem("aaa11111", null),
                todoItem("bbb22222", Map.of("updated_at", 2000L))));
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(r.getBody().get("applied")).isEqualTo(List.of(true, true));
        assertThat(((Number) r.getBody().get("cursor")).longValue()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void push_lwwStaleRejected_contentKept() {
        String t = register("alice", "d");
        push(t, List.of(todoItem("aaa11111", Map.of("text", "新版", "updated_at", 2000L))));
        ResponseEntity<Map> r = push(t, List.of(todoItem("aaa11111", Map.of("text", "旧版", "updated_at", 1000L))));
        assertThat(r.getBody().get("applied")).isEqualTo(List.of(false));
        List<Map<String, Object>> changes = (List<Map<String, Object>>) pull(t, 0).getBody().get("changes");
        assertThat(changes.get(0).get("text")).isEqualTo("新版");
    }

    @Test
    void push_sameUuidSecondPushSameContentNewerTimestamp_applied() {
        String t = register("alice", "d");
        assertThat(push(t, List.of(todoItem("aaa11111", Map.of("text", "同内容", "updated_at", 1000L))))
                .getBody().get("applied")).isEqualTo(List.of(true));
        // 同 uuid 第二次 push 相同内容（updated_at 前拨）→ 新于现存即应用
        ResponseEntity<Map> r = push(t, List.of(
                todoItem("aaa11111", Map.of("text", "同内容", "updated_at", 2000L))));
        assertThat(r.getBody().get("applied")).isEqualTo(List.of(true));
        // 同 uuid 推送更旧时间戳的不同内容 → LWW 丢弃，行保持 2000 版
        ResponseEntity<Map> stale = push(t, List.of(
                todoItem("aaa11111", Map.of("text", "旧到回退", "updated_at", 1500L))));
        assertThat(stale.getBody().get("applied")).isEqualTo(List.of(false));
        List<Map<String, Object>> changes = (List<Map<String, Object>>) pull(t, 0).getBody().get("changes");
        assertThat(changes).hasSize(1);
        assertThat(changes.get(0).get("text")).isEqualTo("同内容");
        assertThat(((Number) changes.get(0).get("updated_at")).longValue()).isEqualTo(2000L);
    }

    @Test
    void responses_carryServerTime_epochMillis() {
        String t = register("alice", "d");
        long before = System.currentTimeMillis();
        ResponseEntity<Map> pr = push(t, List.of(todoItem("srv00001", null)));
        ResponseEntity<Map> pl = pull(t, 0);
        long after = System.currentTimeMillis();
        // 字段名必须恰为 serverTime（v1.3.1 契约，mobile 端用于 LWW 时钟域校正）
        assertThat(pr.getBody()).containsKeys("applied", "cursor", "serverTime");
        assertThat(pl.getBody()).containsKeys("changes", "cursor", "serverTime");
        long pushTime = ((Number) pr.getBody().get("serverTime")).longValue();
        long pullTime = ((Number) pl.getBody().get("serverTime")).longValue();
        assertThat(pushTime).isBetween(before, after);
        assertThat(pullTime).isBetween(before, after);
    }

    @Test
    void push_clockClamp_serverTimeAdopted() {
        String t = register("alice", "d");
        long ahead = System.currentTimeMillis() + 10 * 60 * 1000L;
        ResponseEntity<Map> r = push(t, List.of(todoItem("aaa11111", Map.of("updated_at", ahead))));
        assertThat(r.getBody().get("applied")).isEqualTo(List.of(true));
        List<Map<String, Object>> changes = (List<Map<String, Object>>) pull(t, 0).getBody().get("changes");
        long clamped = ((Number) changes.get(0).get("updated_at")).longValue();
        assertThat(clamped).isLessThan(ahead);
        assertThat(Math.abs(clamped - System.currentTimeMillis())).isLessThan(30_000L);
    }

    @Test
    void push_invalidItems_400() {
        String t = register("alice", "d");
        List<List<Map<String, Object>>> cases = List.of(
                List.of(todoItem("", null)),
                List.of(todoItem("x", Map.of("date", "2026-13-40"))),
                List.of(todoItem("x", Map.of("date", "not-a-date"))),
                List.of(todoItem("x", Map.of("type", "memo"))),
                List.of(todoItem("x", Map.of("time", "25:00"))),
                List.of(todoItem("x", Map.of("remindMinutes", 800))),
                List.of(todoItem("x", Map.of("remindMinutes", -2))),
                List.of(todoItem("x", Map.of("updated_at", -1L))),
                List.of(new HashMap<>(Map.of("uuid", "x", "type", "todo", "date", "2026-12-09"))));
        for (List<Map<String, Object>> items : cases) {
            assertThat(push(t, items).getStatusCode().value())
                    .as("items=%s", items).isEqualTo(400);
        }
        assertThat(api("POST", "/api/v1/sync/push", t, Map.of()).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void push_requiresAuth() {
        assertThat(api("POST", "/api/v1/sync/push", null, Map.of("items", List.of())).getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void pull_incrementalByCursor_withRevMeta() {
        String t = register("alice", "d");
        push(t, List.of(todoItem("aaa11111", null)));
        ResponseEntity<Map> p1 = pull(t, 0);
        assertThat((List<?>) p1.getBody().get("changes")).hasSize(1);
        long c1 = ((Number) p1.getBody().get("cursor")).longValue();
        push(t, List.of(todoItem("bbb22222", null)));
        ResponseEntity<Map> p2 = pull(t, c1);
        List<Map<String, Object>> changes = (List<Map<String, Object>>) p2.getBody().get("changes");
        assertThat(changes).hasSize(1);
        assertThat(changes.get(0).get("uuid")).isEqualTo("bbb22222");
        assertThat(((Number) changes.get(0).get("rev")).longValue()).isGreaterThan(c1);
    }

    @Test
    void pull_paginationAndBeyondCursor() {
        String t = register("alice", "d");
        push(t, List.of(todoItem("aaa11111", null), todoItem("bbb22222", null), todoItem("ccc33333", null)));
        java.util.Set<String> seen = new java.util.HashSet<>();
        long cursor = 0;
        for (int i = 0; i < 10; i++) {
            ResponseEntity<Map> r = api("GET", "/api/v1/sync/pull?cursor=" + cursor + "&limit=1", t, null);
            List<Map<String, Object>> changes = (List<Map<String, Object>>) r.getBody().get("changes");
            if (changes.isEmpty()) {
                break;
            }
            changes.forEach(c -> seen.add((String) c.get("uuid")));
            cursor = ((Number) r.getBody().get("cursor")).longValue();
        }
        assertThat(seen).hasSize(3);
        ResponseEntity<Map> beyond = pull(t, 999_999);
        assertThat((List<?>) beyond.getBody().get("changes")).isEmpty();
        assertThat(((Number) beyond.getBody().get("cursor")).longValue()).isEqualTo(999_999);
    }

    @Test
    void pull_paramsValidated() {
        String t = register("alice", "d");
        for (String q : List.of("cursor=abc", "cursor=-1", "limit=0", "limit=501", "limit=1.5")) {
            assertThat(api("GET", "/api/v1/sync/pull?" + q, t, null).getStatusCode().value()).isEqualTo(400);
        }
    }

    @Test
    void multiUser_isolated() {
        String alice = register("alice", "d");
        String bob = register("bob", "d");
        push(alice, List.of(todoItem("aaa11111", null)));
        ResponseEntity<Map> r = pull(bob, 0);
        assertThat((List<?>) r.getBody().get("changes")).isEmpty();
    }

    @Test
    void twoClientReconcile_fullLoop() {
        String[] c = twoClients("alice");
        String desktop = c[0], phone = c[1];
        // ① 桌面推送
        push(desktop, List.of(todoItem("job00001", Map.of("text", "桌面写的", "updated_at", 1000L))));
        // ② 手机拉取可见
        List<Map<String, Object>> p1 = (List<Map<String, Object>>) pull(phone, 0).getBody().get("changes");
        assertThat(p1.stream().anyMatch(x -> "job00001".equals(x.get("uuid")))).isTrue();
        // ③ 手机完成（更大 updated_at）
        push(phone, List.of(todoItem("job00001", Map.of("done", true, "updated_at", 5000L))));
        // ④ 桌面旧版本推送 → applied:false
        ResponseEntity<Map> r4 = push(desktop, List.of(todoItem("job00001", Map.of("done", false, "updated_at", 2000L))));
        assertThat(r4.getBody().get("applied")).isEqualTo(List.of(false));
        // ⑤ 桌面回拉拿到完成态
        List<Map<String, Object>> p5 = (List<Map<String, Object>>) pull(desktop, 0).getBody().get("changes");
        assertThat(p5.stream().filter(x -> "job00001".equals(x.get("uuid"))).findFirst().orElseThrow()
                .get("done")).isEqualTo(true);
        // ⑥ 桌面用更新时间戳改回 → 胜出
        push(desktop, List.of(todoItem("job00001", Map.of("done", false, "text", "桌面改回", "updated_at", 9000L))));
        List<Map<String, Object>> p7 = (List<Map<String, Object>>) pull(phone, 0).getBody().get("changes");
        Map<String, Object> job2 = p7.stream().filter(x -> "job00001".equals(x.get("uuid"))).findFirst().orElseThrow();
        assertThat(job2.get("done")).isEqualTo(false);
        assertThat(job2.get("text")).isEqualTo("桌面改回");
    }

    @Test
    void tombstone_propagatesThenSweeps() {
        String t = register("alice", "d");
        push(t, List.of(todoItem("gone00001", Map.of("deleted", true))));
        List<Map<String, Object>> p = (List<Map<String, Object>>) pull(t, 0).getBody().get("changes");
        assertThat(p.get(0).get("deleted")).isEqualTo(true);
        // 清扫：SweepSyncItems 用 keepDays=0 清不掉当前时刻（cutoff=now，< 严格小于），
        // 用 Service 直测在 TombstoneSweepTest；此处仅验下发语义
    }

    @Test
    void pull_malformedData_fallsBackToDefaultFields() {
        String t = register("alice", "d");
        assertThat(push(t, List.of(todoItem("badjson01", null))).getStatusCode().value()).isEqualTo(200);
        // 直改库把 data 破坏成非法 JSON，固化 toDto 兜底分支：不 500，载荷字段按 DTO 默认值下发
        Long userId = jdbc.queryForObject("SELECT id FROM users WHERE username = 'alice'", Long.class);
        jdbc.update("UPDATE sync_items SET data = ? WHERE user_id = ? AND uuid = ?",
                "not-json{{", userId, "badjson01");
        ResponseEntity<Map> r = pull(t, 0);
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        List<Map<String, Object>> changes = (List<Map<String, Object>>) r.getBody().get("changes");
        assertThat(changes).hasSize(1);
        Map<String, Object> it = changes.get(0);
        // 非载荷字段照常下发（解析失败只影响 data 内的载荷）
        assertThat(it.get("uuid")).isEqualTo("badjson01");
        assertThat(it.get("type")).isEqualTo("todo");
        assertThat(it.get("date")).isEqualTo("2026-12-09");
        assertThat(((Number) it.get("rev")).longValue()).isPositive();
        // 载荷字段 = SyncItemDto 默认形态：空串 / false / -1
        assertThat(it.get("text")).isEqualTo("");
        assertThat(it.get("title")).isEqualTo("");
        assertThat(it.get("desc")).isEqualTo("");
        assertThat(it.get("time")).isEqualTo("");
        assertThat(it.get("done")).isEqualTo(false);
        assertThat(it.get("remindMinutes")).isEqualTo(-1);
    }

    @Test
    void push_batchOver500_400() {
        String t = register("alice", "d");
        // 单批 >500 条：门口整批拒绝（协议 §3 上限），不入库不落任何条目
        java.util.List<Map<String, Object>> big = new java.util.ArrayList<>();
        for (int i = 0; i < 501; i++) {
            big.add(todoItem(String.format("batch%03d", i), null));
        }
        assertThat(push(t, big).getStatusCode().value()).isEqualTo(400);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM sync_items WHERE user_id = (SELECT id FROM users WHERE username = 'alice')",
                Integer.class)).isZero();
    }

    @Test
    void pull_missingRemindMinutesAndMalformedData_toDtoFallback() {
        String t = register("alice", "d");
        assertThat(push(t, List.of(todoItem("keep00001", null))).getStatusCode().value()).isEqualTo(200);
        // jdbc 直插两行：合法 JSON 但缺 remindMinutes 等键 / 非法 JSON——toDto 兜底
        // （缺键 getOrDefault 默认值、remind 非数值落 -1、解析失败按空字段下发），不 500
        Long userId = jdbc.queryForObject("SELECT id FROM users WHERE username = 'alice'", Long.class);
        jdbc.update("INSERT INTO sync_items (user_id, uuid, type, date, data, deleted, updated_at, rev) "
                        + "VALUES (?, ?, 'todo', '2026-12-14', ?, 0, 1000, 101)",
                userId, "noremind01", "{\"text\":\"只有文本\"}");
        jdbc.update("INSERT INTO sync_items (user_id, uuid, type, date, data, deleted, updated_at, rev) "
                        + "VALUES (?, ?, 'todo', '2026-12-14', ?, 0, 1000, 102)",
                userId, "badjson02", "broken{");
        ResponseEntity<Map> r = pull(t, 0);
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        List<Map<String, Object>> changes = (List<Map<String, Object>>) r.getBody().get("changes");
        assertThat(changes).hasSize(3);
        Map<String, Object> noRemind = changes.stream()
                .filter(c -> "noremind01".equals(c.get("uuid"))).findFirst().orElseThrow();
        // 缺 remindMinutes 键：非数值兜底 -1；缺 title/desc/time 键：getOrDefault 空串
        assertThat(noRemind.get("remindMinutes")).isEqualTo(-1);
        assertThat(noRemind.get("text")).isEqualTo("只有文本");
        assertThat(noRemind.get("title")).isEqualTo("");
        assertThat(noRemind.get("time")).isEqualTo("");
        assertThat(noRemind.get("done")).isEqualTo(false);
        Map<String, Object> badJson = changes.stream()
                .filter(c -> "badjson02".equals(c.get("uuid"))).findFirst().orElseThrow();
        assertThat(badJson.get("text")).isEqualTo("");
        assertThat(badJson.get("remindMinutes")).isEqualTo(-1);
    }

    @Test
    void push_unknownFieldIgnored_notStoredNotEchoed() {
        String t = register("alice", "d");
        // 协议 §7 未知字段忽略：夹带协议外字段不报错、不落库、不回显
        ResponseEntity<Map> r = push(t, List.of(todoItem("extra00001", Map.of("hackerField", 123))));
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(r.getBody().get("applied")).isEqualTo(List.of(true));
        Long userId = jdbc.queryForObject("SELECT id FROM users WHERE username = 'alice'", Long.class);
        String data = jdbc.queryForObject(
                "SELECT data FROM sync_items WHERE user_id = ? AND uuid = ?", String.class, userId, "extra00001");
        assertThat(data).doesNotContain("hackerField");
        List<Map<String, Object>> changes = (List<Map<String, Object>>) pull(t, 0).getBody().get("changes");
        assertThat(changes).hasSize(1);
        assertThat(changes.get(0)).doesNotContainKey("hackerField");
        assertThat(changes.get(0).get("text")).isEqualTo("t-extra00001"); // 已知字段不受影响
    }
}
