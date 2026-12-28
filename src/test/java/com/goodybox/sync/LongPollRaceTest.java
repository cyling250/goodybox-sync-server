package com.goodybox.sync;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.fail;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 长轮询竞态修复固化（协议 v1.3 §4.4）：先推后挂立即返回、双挂单同刻双唤醒、
 * 超时/唤醒交叠无 5xx。全程无硬等待，future + 超时上限确定性收尾。
 *
 * 上下文拆分：本类用 1000ms 短超时跑用例 1/3（确定性超时；1000 是 app.long-poll-timeout-ms
 * 的启动校验下界 @Min(1000)，再短上下文起不来）；用例 2（双挂单双唤醒）
 * 放同文件 LongPollRaceWakeTest 的独立上下文（超时恢复 25s）——200ms 语境下
 * "确认挂住"的等待窗口会吃掉唤醒-超时竞态余量（顺序各等 ~100ms 恰好耗尽短超时），
 * 无法稳定区分"挂单丢失等超时"与"被唤醒"；25s 语境下丢失的挂单只能等 25s 超时，
 * 10s 上限内取不到即坐实丢失。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.long-poll-timeout-ms=1000")
class LongPollRaceTest extends AbstractApiTest {

    /** 用例 1：先推后挂立即返回（不挂起，返回当前基线游标） */
    @Test
    void waitAfterPush_returnsImmediately() {
        String t = register("race-dave", "d");
        ResponseEntity<Map> push = api("POST", "/api/v1/sync/push", t,
                Map.of("items", List.of(todoItem("raceA-1", null), todoItem("raceA-2", null))));
        assertThat(push.getStatusCode().value()).isEqualTo(200);
        long baseline = ((Number) push.getBody().get("cursor")).longValue();

        long t0 = System.currentTimeMillis();
        ResponseEntity<Map> w = api("GET", "/api/v1/sync/wait?cursor=0", t, null);
        long cost = System.currentTimeMillis() - t0;
        assertThat(w.getStatusCode().value()).isEqualTo(200);
        assertThat(cost).isLessThan(2000); // 立即返回，不挂起
        assertThat(((Number) w.getBody().get("cursor")).longValue()).isEqualTo(baseline);
    }

    /** 用例 3：超时/唤醒交叠 20 轮——挂单超时返回基线后立刻 push，覆盖 stale waiter
     *  再唤醒路径与防御 catch，全程不得 5xx、不得抛异常 */
    @Test
    void timeoutWakeOverlap_no5xx_noException() throws Exception {
        String t = register("race-eve", "d");
        long cursor = 0;
        for (int round = 0; round < 20; round++) {
            final long c = cursor;
            // 挂单（cursor=当前基线）→ 等其 1000ms 超时安静返回基线
            CompletableFuture<ResponseEntity<Map>> hanging =
                    CompletableFuture.supplyAsync(() -> api("GET", "/api/v1/sync/wait?cursor=" + c, t, null));
            ResponseEntity<Map> quiet = hanging.get(5, TimeUnit.SECONDS);
            assertThat(quiet.getStatusCode().value()).isEqualTo(200);
            assertThat(((Number) quiet.getBody().get("cursor")).longValue()).isEqualTo(c);

            // 超时响应刚回、服务端摘单可能未完成时立刻 push：不得 5xx/异常
            ResponseEntity<Map> push = api("POST", "/api/v1/sync/push", t,
                    Map.of("items", List.of(todoItem("raceC-" + round, null))));
            assertThat(push.getStatusCode().value()).isEqualTo(200);
            assertThat(((Number) push.getBody().get("cursor")).longValue()).isEqualTo(c + 1);
            cursor++;
        }
    }
}

/**
 * 用例 2：双挂单同刻唤醒（独立上下文，超时恢复默认 25s，拆分理由见 LongPollRaceTest 头注释）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.long-poll-timeout-ms=25000")
@ActiveProfiles("test")
class LongPollRaceWakeTest extends AbstractApiTest {

    @Test
    void twoConcurrentWaiters_bothWokenBySinglePush() throws Exception {
        String t = register("race-frank", "d");
        // 先落 2 条确定基线 B0
        ResponseEntity<Map> setup = api("POST", "/api/v1/sync/push", t,
                Map.of("items", List.of(todoItem("raceB-1", null), todoItem("raceB-2", null))));
        assertThat(setup.getStatusCode().value()).isEqualTo(200);
        long baseline = ((Number) setup.getBody().get("cursor")).longValue();

        // 双挂单（cursor=B0）：守护线程池挂起，各 300ms 无响应（TimeoutException）即确认挂住
        ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
            Thread tt = new Thread(r);
            tt.setDaemon(true);
            return tt;
        });
        try {
            Future<ResponseEntity<Map>> f1 = pool.submit(
                    () -> api("GET", "/api/v1/sync/wait?cursor=" + baseline, t, null));
            Future<ResponseEntity<Map>> f2 = pool.submit(
                    () -> api("GET", "/api/v1/sync/wait?cursor=" + baseline, t, null));
            for (Future<ResponseEntity<Map>> f : List.of(f1, f2)) {
                try {
                    ResponseEntity<Map> early = f.get(300, TimeUnit.MILLISECONDS);
                    fail("挂单未挂住即提前返回：" + early.getStatusCode() + " " + early.getBody());
                } catch (TimeoutException expected) {
                    // 仍挂起
                }
            }

            // push 3 条 → 两挂单均应被唤醒：10s 内返回且游标均为新游标；
            // 若挂单被唤醒逻辑丢失则只能等 25s 超时，10s 内取不到即失败
            ResponseEntity<Map> push = api("POST", "/api/v1/sync/push", t,
                    Map.of("items", List.of(
                            todoItem("raceB-3", null), todoItem("raceB-4", null), todoItem("raceB-5", null))));
            assertThat(push.getStatusCode().value()).isEqualTo(200);
            long newCursor = ((Number) push.getBody().get("cursor")).longValue();
            assertThat(newCursor).isEqualTo(baseline + 3);

            ResponseEntity<Map> r1 = f1.get(10, TimeUnit.SECONDS);
            ResponseEntity<Map> r2 = f2.get(10, TimeUnit.SECONDS);
            assertThat(r1.getStatusCode().value()).isEqualTo(200);
            assertThat(r2.getStatusCode().value()).isEqualTo(200);
            assertThat(((Number) r1.getBody().get("cursor")).longValue()).isEqualTo(newCursor);
            assertThat(((Number) r2.getBody().get("cursor")).longValue()).isEqualTo(newCursor);
        } finally {
            pool.shutdownNow();
        }
    }
}
