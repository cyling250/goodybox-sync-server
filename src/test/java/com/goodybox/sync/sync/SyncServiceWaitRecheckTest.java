package com.goodybox.sync.sync;

import com.goodybox.sync.auth.AuthService;
import com.goodybox.sync.auth.LoginLogService;
import com.goodybox.sync.config.AppProperties;
import com.goodybox.sync.dal.mapper.SyncItemMapper;
import com.goodybox.sync.sync.dto.WaitResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.context.request.async.DeferredResult;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 长轮询挂单窗口闭合复查的确定性交错单测（wait 挂单后 maxRev 二次复查）。
 * 竞态窗口在"读 baseline"与"list.add 挂单"两次 mapper 调用之间，集成层面
 * 无法从外部确定性插桩（HTTP 层排不进这几微秒的窗口），故用 mock mapper
 * 精确编排交错：第一次 maxRev 回旧基线（走挂单），第二次回新游标（push 已
 * 在窗口内提交落库），waiter 必须当场自答而非干等超时。
 */
class SyncServiceWaitRecheckTest {

    private SyncItemMapper itemMapper;
    private SyncService service;
    private AtomicInteger maxRevCalls;

    @BeforeEach
    void setUp() {
        itemMapper = mock(SyncItemMapper.class);
        service = new SyncService(itemMapper, new AppProperties(), mock(LoginLogService.class),
                mock(AuthService.class));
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
}
