package com.goodybox.sync;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * rev 并发取号正确性（协议 §4）：双设备并发 push 串行化取号（无重复 rev、无静默丢失）、
 * 新账号并发首推边界（唯一约束兜底 400）、并发同名注册（恰好一胜一 400）。
 * 全程走 HTTP（随机端口），每轮 CountDownLatch 对齐双发，join + 超时上限确定性收尾；
 * HTTP 客户端每设备独立实例（Apache HttpClient5 工厂，线程安全）。
 */
class SyncConcurrencyTest extends AbstractApiTest {

    @Autowired
    private RestTemplateBuilder builder;

    @Autowired
    private JdbcTemplate jdbc;

    /** 每设备独立 HTTP 客户端（同基座口径：Apache HttpClient5 工厂 + 随机端口根地址） */
    private RestTemplate newClient() {
        return builder.rootUri(http.getRootUri()).build();
    }

    /** 同基座 api 口径，但把 4xx/5xx 转回 ResponseEntity（RestTemplate 默认对非 2xx 抛异常，并发断言需要拿到状态码） */
    private ResponseEntity<Map> api(RestTemplate client, String method, String path, String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        try {
            @SuppressWarnings("unchecked")
            ResponseEntity<Map> r = client.exchange(path, HttpMethod.valueOf(method),
                    body == null ? new HttpEntity<>(headers) : new HttpEntity<>(body, headers), Map.class);
            return r;
        } catch (org.springframework.web.client.HttpStatusCodeException e) {
            return ResponseEntity.status(e.getStatusCode()).build();
        }
    }

    @SuppressWarnings("unchecked")
    private ResponseEntity<Map> push(RestTemplate client, String token, List<Map<String, Object>> items) {
        return api(client, "POST", "/api/v1/sync/push", token, Map.of("items", items));
    }

    /** 守护线程池（极端挂死也不拖 JVM 退出）+ latch 对齐双发：等齐后同时放行，超时上限收尾 */
    @SuppressWarnings("unchecked")
    private <T> List<T> racePair(Callable<T> c1, Callable<T> c2, long timeoutSeconds) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        });
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> fs = new ArrayList<>();
            for (Callable<T> c : List.of(c1, c2)) {
                fs.add(pool.submit(() -> {
                    ready.countDown();
                    go.await(timeoutSeconds, TimeUnit.SECONDS);
                    return c.call();
                }));
            }
            assertThat(ready.await(timeoutSeconds, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<T> out = new ArrayList<>();
            for (Future<T> f : fs) {
                out.add(f.get(timeoutSeconds, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    /** 全表无重复 (user_id, rev)（唯一约束兜底的直接取证） */
    private void assertNoDuplicateRev() {
        Integer dupGroups = jdbc.queryForObject(
                "SELECT COUNT(*) FROM (SELECT user_id, rev FROM sync_items GROUP BY user_id, rev HAVING COUNT(*) > 1)",
                Integer.class);
        assertThat(dupGroups).isZero();
    }

    @Test
    void concurrentPush_twoDevices_noDuplicateRev_noLoss() throws Exception {
        register("alice", "desktop");
        String t1 = login("alice", "password123", "deviceA");
        String t2 = login("alice", "password123", "deviceB");
        RestTemplate c1 = newClient();
        RestTemplate c2 = newClient();

        // 预热：空账号并发首推是测试 2 的专属边界（唯一约束兜底允许 400），此处先单线程落 3 行
        // 让 10 轮并发全部运行在"有行可锁"的稳态，保证 200/200 断言确定性
        ResponseEntity<Map> warm = push(c1, t1, List.of(
                todoItem("warmA-1", null), todoItem("warmA-2", null), todoItem("warmA-3", null)));
        assertThat(warm.getStatusCode().value()).isEqualTo(200);

        for (int round = 0; round < 10; round++) {
            final int r = round;
            List<ResponseEntity<Map>> rs = racePair(
                    () -> push(c1, t1, List.of(
                            todoItem("concA" + r + "-1", null),
                            todoItem("concA" + r + "-2", null),
                            todoItem("concA" + r + "-3", null))),
                    () -> push(c2, t2, List.of(
                            todoItem("concB" + r + "-1", null),
                            todoItem("concB" + r + "-2", null),
                            todoItem("concB" + r + "-3", null))),
                    15);
            // 两设备并发 push 全部落库成功：无 5xx、无 400（无静默丢失的直接取证）
            assertThat(rs.get(0).getStatusCode().value()).isEqualTo(200);
            assertThat(rs.get(1).getStatusCode().value()).isEqualTo(200);
        }

        assertNoDuplicateRev();
        // 活行总数 = 3 预热 + 60 并发；pull 游标与变更数一致（60 条并发行全部可见）
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM sync_items WHERE user_id = " +
                "(SELECT id FROM users WHERE username = 'alice')", Integer.class);
        assertThat(total).isEqualTo(63);
        ResponseEntity<Map> pull = api(c1, "GET", "/api/v1/sync/pull?cursor=0", t1, null);
        assertThat(pull.getStatusCode().value()).isEqualTo(200);
        assertThat(((Number) pull.getBody().get("cursor")).longValue()).isEqualTo(63L);
        assertThat((List<?>) pull.getBody().get("changes")).hasSize(63);
    }

    @Test
    void concurrentFirstPush_freshAccount_noDuplicateRev_noSilentLoss() throws Exception {
        register("bob", "desktop");
        String t1 = login("bob", "password123", "deviceA");
        String t2 = login("bob", "password123", "deviceB");
        RestTemplate c1 = newClient();
        RestTemplate c2 = newClient();

        // 全新账号（无行可锁）双线程同刻首推：两事务都算 rev=1，一方被唯一约束兜底为 400
        List<ResponseEntity<Map>> rs = racePair(
                () -> push(c1, t1, List.of(
                        todoItem("freshA-1", null), todoItem("freshA-2", null), todoItem("freshA-3", null))),
                () -> push(c2, t2, List.of(
                        todoItem("freshB-1", null), todoItem("freshB-2", null), todoItem("freshB-3", null))),
                15);
        int okBatches = 0;
        int conflictBatches = 0;
        for (ResponseEntity<Map> r : rs) {
            int code = r.getStatusCode().value();
            assertThat(code).isIn(200, 400); // 绝不 5xx
            if (code == 200) {
                okBatches++;
            } else {
                conflictBatches++;
            }
        }
        assertThat(okBatches).isGreaterThanOrEqualTo(1); // 至少一方成功

        assertNoDuplicateRev();
        // 无静默丢失：落库行数 + 4xx 批次数×批大小 = 推送总数（6）
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM sync_items WHERE user_id = " +
                "(SELECT id FROM users WHERE username = 'bob')", Integer.class);
        assertThat(total + conflictBatches * 3).isEqualTo(6);
        // 落库批 rev 从 1 起连续，pull 游标与行数一致
        ResponseEntity<Map> pull = api(c1, "GET", "/api/v1/sync/pull?cursor=0", t1, null);
        assertThat(pull.getStatusCode().value()).isEqualTo(200);
        assertThat(((Number) pull.getBody().get("cursor")).longValue()).isEqualTo(total.longValue());
        assertThat((List<?>) pull.getBody().get("changes")).hasSize(total);
    }

    @Test
    void concurrentPush_sameUuid_identicalContent_noBatchFailure() throws Exception {
        register("dave", "desktop");
        String t1 = login("dave", "password123", "deviceA");
        String t2 = login("dave", "password123", "deviceB");
        RestTemplate c1 = newClient();
        RestTemplate c2 = newClient();

        // P0 回归：双设备同刻并发首推同一 uuid（同内容同 updated_at）。旧实现双方都判
        // existing==null 双 insert 撞 PK (user_id,uuid)，DuplicateKeyException 冒泡废掉整批
        // 400「数据冲突」；修复后败方单条转 LWW 重读重判：updated_at 不新于现存 → applied:false
        List<ResponseEntity<Map>> rs = racePair(
                () -> push(c1, t1, List.of(
                        todoItem("dup00001", Map.of("text", "同文")),
                        todoItem("dup00002", Map.of("text", "同文")))),
                () -> push(c2, t2, List.of(
                        todoItem("dup00001", Map.of("text", "同文")),
                        todoItem("dup00002", Map.of("text", "同文")))),
                15);
        // 双批都 200：败方整批不再被撞键条目牵连（P0 断言点）
        assertThat(rs.get(0).getStatusCode().value()).isEqualTo(200);
        assertThat(rs.get(1).getStatusCode().value()).isEqualTo(200);
        // 恰好一方全胜 [true,true]，另一方整批 [false,false]（同 updated_at 下 LWW 判定确定；
        // 谁先落库随竞态，不固定指派）
        List<?> ap1 = (List<?>) rs.get(0).getBody().get("applied");
        List<?> ap2 = (List<?>) rs.get(1).getBody().get("applied");
        assertThat(List.of(ap1, ap2))
                .containsExactlyInAnyOrder(List.of(true, true), List.of(false, false));
        // 无重复落库：两 uuid 恰好各一行（撞键方未再 insert）
        Integer rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sync_items WHERE user_id = " +
                        "(SELECT id FROM users WHERE username = 'dave')", Integer.class);
        assertThat(rows).isEqualTo(2);
    }

    @Test
    void concurrentPush_sameUuid_newerContent_lwwWins() throws Exception {
        register("erin", "desktop");
        String t1 = login("erin", "password123", "deviceA");
        String t2 = login("erin", "password123", "deviceB");
        RestTemplate c1 = newClient();
        RestTemplate c2 = newClient();

        // 败方撞键后重读转入 LWW 更新路径：updated_at 更新的推送内容必须最终胜出落库
        List<ResponseEntity<Map>> rs = racePair(
                () -> push(c1, t1, List.of(
                        todoItem("dup10001", Map.of("text", "旧", "updated_at", 1000L)))),
                () -> push(c2, t2, List.of(
                        todoItem("dup10001", Map.of("text", "新", "updated_at", 9000L)))),
                15);
        assertThat(rs.get(0).getStatusCode().value()).isEqualTo(200);
        assertThat(rs.get(1).getStatusCode().value()).isEqualTo(200);
        // 新版本方恒 applied:true（先到即 insert；后到撞键转更新）；旧版本方按先后顺序不定
        assertThat(rs.get(1).getBody().get("applied")).isEqualTo(List.of(true));
        assertThat((List<?>) rs.get(0).getBody().get("applied")).hasSize(1);
        // 恰好一行且为新版本内容
        Integer rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sync_items WHERE user_id = " +
                        "(SELECT id FROM users WHERE username = 'erin') AND uuid = 'dup10001'",
                Integer.class);
        assertThat(rows).isEqualTo(1);
        ResponseEntity<Map> pull = api(c1, "GET", "/api/v1/sync/pull?cursor=0", t1, null);
        List<Map<String, Object>> changes = (List<Map<String, Object>>) pull.getBody().get("changes");
        assertThat(changes).hasSize(1);
        assertThat(changes.get(0).get("text")).isEqualTo("新");
        assertThat(((Number) changes.get(0).get("updated_at")).longValue()).isEqualTo(9000L);
    }

    @Test
    void concurrentRegister_sameUsername_oneWinsOne400() throws Exception {
        RestTemplate c1 = newClient();
        RestTemplate c2 = newClient();
        List<ResponseEntity<Map>> rs = racePair(
                () -> api(c1, "POST", "/api/v1/auth/register", null, Map.of(
                        "username", "carol", "password", "password123",
                        "invite", "TEST-INVITE", "deviceName", "dA")),
                () -> api(c2, "POST", "/api/v1/auth/register", null, Map.of(
                        "username", "carol", "password", "password123",
                        "invite", "TEST-INVITE", "deviceName", "dB")),
                15);
        int ok = 0;
        int conflict = 0;
        for (ResponseEntity<Map> r : rs) {
            int code = r.getStatusCode().value();
            assertThat(code).isIn(200, 400); // 绝不 5xx
            if (code == 200) {
                ok++;
            } else {
                conflict++;
            }
        }
        assertThat(ok).isEqualTo(1);
        assertThat(conflict).isEqualTo(1);
        // 恰好一个账号落库（败者事务整体回滚，无半截设备行）
        Integer users = jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE username = 'carol'", Integer.class);
        assertThat(users).isEqualTo(1);
        Integer devices = jdbc.queryForObject(
                "SELECT COUNT(*) FROM devices WHERE user_id = (SELECT id FROM users WHERE username = 'carol')",
                Integer.class);
        assertThat(devices).isEqualTo(1);
    }
}
