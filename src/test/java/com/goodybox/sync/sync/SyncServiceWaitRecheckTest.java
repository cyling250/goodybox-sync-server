package com.goodybox.sync.sync;

import com.goodybox.sync.auth.LoginLogService;
import com.goodybox.sync.common.ApiException;
import com.goodybox.sync.config.AppProperties;
import com.goodybox.sync.dal.dataobject.SyncItemDO;
import com.goodybox.sync.dal.mapper.SyncItemMapper;
import com.goodybox.sync.sync.dto.SyncItemDto;
import com.goodybox.sync.sync.dto.WaitResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.context.request.async.DeferredResult;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 长轮询挂单窗口闭合复查与边界护栏的确定性单测：
 * 1. wait 挂单窗口内 push 落库的二次复查自答；
 * 2. 负游标参数拦截（400）；
 * 3. 单账号并发挂单上限驱逐最老挂单；
 * 4. 全 applied:false 的空操作推送不误唤醒挂起的长轮询。
 */
class SyncServiceWaitRecheckTest {

    private SyncItemMapper itemMapper;
    private SyncService service;
    private AtomicInteger maxRevCalls;

    @BeforeEach
    void setUp() {
        itemMapper = mock(SyncItemMapper.class);
        service = new SyncService(itemMapper, new AppProperties(), mock(LoginLogService.class));
        maxRevCalls = new AtomicInteger();
    }

    /** push 落在窗口内：复查读到新游标 → 当场返回新游标（不挂起、不等超时） */
    @Test
    void pushLandingBetweenBaselineReadAndRegistration_answersImmediatelyByRecheck() {
        when(itemMapper.maxRev(1L)).thenAnswer(
                inv -> maxRevCalls.incrementAndGet() <= 1 ? 5L : 7L);

        DeferredResult<WaitResponse> result = service.wait(1L, 5L);

        assertThat(result.hasResult()).isTrue();
        assertThat(result.getResult()).isEqualTo(new WaitResponse(7L));
    }

    /** 窗口内无 push（两次读数一致）→ 保持挂单原状，等 push 唤醒或超时兜底 */
    @Test
    void noPushInWindow_staysRegisteredWithoutEarlyResult() {
        when(itemMapper.maxRev(1L)).thenAnswer(
                inv -> maxRevCalls.incrementAndGet() <= 1 ? 5L : 5L);

        DeferredResult<WaitResponse> result = service.wait(1L, 5L);

        assertThat(result.hasResult()).isFalse();
    }

    /** 非法负游标应被拒绝（与 pull 保持一致返回 400） */
    @Test
    void negativeCursor_rejectedWithBadRequest() {
        assertThatThrownBy(() -> service.wait(1L, -1L))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("cursor");
    }

    /** 超出单账号最大并发挂单数时，最老挂单应被立即以当前基线游标释放 */
    @Test
    void exceedingMaxWaitersPerUser_evictsOldestWaiter() {
        when(itemMapper.maxRev(1L)).thenReturn(5L);

        List<DeferredResult<WaitResponse>> results = new ArrayList<>();
        for (int i = 0; i <= SyncService.MAX_WAITERS_PER_USER; i++) {
            results.add(service.wait(1L, 5L));
        }

        assertThat(results.get(0).hasResult()).isTrue();
        assertThat(results.get(0).getResult()).isEqualTo(new WaitResponse(5L));
        assertThat(results.get(results.size() - 1).hasResult()).isFalse();
    }

    /** 全部条目 applied:false 的陈旧推送不应无效唤醒在线长轮询 */
    @Test
    void noopPushWithAllRejected_doesNotWakeWaiters() {
        when(itemMapper.maxRev(1L)).thenReturn(5L);
        DeferredResult<WaitResponse> waiter = service.wait(1L, 5L);
        assertThat(waiter.hasResult()).isFalse();

        SyncItemDO existing = new SyncItemDO();
        existing.setUserId(1L);
        existing.setUuid("stale-1");
        existing.setUpdatedAt(9_000L);
        when(itemMapper.selectOne(any())).thenReturn(existing);

        SyncItemDto stale = new SyncItemDto();
        stale.uuid = "stale-1";
        stale.type = "todo";
        stale.date = "2026-12-21";
        stale.text = "旧内容";
        stale.title = "旧标题";
        stale.desc = "";
        stale.time = "";
        stale.remindMinutes = -1;
        stale.updated_at = 5_000L;

        service.push(1L, List.of(stale));

        assertThat(waiter.hasResult()).isFalse();
    }
}
