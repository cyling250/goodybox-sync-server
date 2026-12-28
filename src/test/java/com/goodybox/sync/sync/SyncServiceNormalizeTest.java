package com.goodybox.sync.sync;

import com.goodybox.sync.auth.AuthService;
import com.goodybox.sync.auth.LoginLogService;
import com.goodybox.sync.common.ApiException;
import com.goodybox.sync.config.AppProperties;
import com.goodybox.sync.dal.mapper.SyncItemMapper;
import com.goodybox.sync.sync.dto.SyncItemDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;

/**
 * normalize / clampUpdatedAt 纯单测（无 Spring 上下文，mock mapper）：
 * 直调打穿校验面的 null 族与边界分支（数组 null 元素、uuid/date/text/title/desc
 * null、uuid 65 字符、strField 超长、type==null 短路、time 合法短路），
 * 集成层面这些分支已被 @NotBlank/JSON 反序列化部分遮蔽，直调覆盖最直接。
 */
class SyncServiceNormalizeTest {

    private SyncService service;

    @BeforeEach
    void setUp() {
        service = new SyncService(mock(SyncItemMapper.class),
                new AppProperties(), mock(LoginLogService.class), mock(AuthService.class));
    }

    /** 协议 §3 合法条目基线（可按字段覆写） */
    private static SyncItemDto validRaw() {
        SyncItemDto it = new SyncItemDto();
        it.uuid = "norm00001";
        it.type = "todo";
        it.date = "2026-12-14";
        it.title = "标题";
        it.desc = "描述";
        it.text = "正文";
        it.done = false;
        it.time = "";
        it.remindMinutes = -1;
        it.deleted = false;
        it.updated_at = 1000L;
        return it;
    }

    private ApiException normalize(SyncItemDto raw) {
        return catchThrowableOfType(() -> service.normalize(raw), ApiException.class);
    }

    /** 数组 null 元素：整条缺失 400 */
    @Test
    void normalize_nullElement_400() {
        assertThat(normalize(null).getMessage()).isEqualTo("条目缺失");
    }

    /** uuid null（缺字段）与超长（65 字符）：同一门口 400 uuid 非法 */
    @Test
    void normalize_uuidNullOrOver64_400() {
        SyncItemDto nullUuid = validRaw();
        nullUuid.uuid = null;
        assertThat(normalize(nullUuid).getMessage()).isEqualTo("uuid 非法");

        SyncItemDto longUuid = validRaw();
        longUuid.uuid = "u".repeat(65);
        assertThat(normalize(longUuid).getMessage()).isEqualTo("uuid 非法");
    }

    /** date null：400 date 非法（正则短路于 null→空串） */
    @Test
    void normalize_dateNull_400() {
        SyncItemDto it = validRaw();
        it.date = null;
        assertThat(normalize(it).getMessage()).contains("date 非法");
    }

    /** text/title/desc 显式 null：消毒为空串放行，不 400 */
    @Test
    void normalize_textTitleDescNull_normalizedToEmpty() {
        SyncItemDto it = validRaw();
        it.text = null;
        it.title = null;
        it.desc = null;
        SyncItemDto out = service.normalize(it);
        assertThat(out.text).isEmpty();
        assertThat(out.title).isEmpty();
        assertThat(out.desc).isEmpty();
    }

    /** strField 超长：title>100 / text>5000 / desc>10000 各自门口 400 字段超长 */
    @Test
    void normalize_overlongFields_400() {
        SyncItemDto title = validRaw();
        title.title = "长".repeat(101);
        assertThat(normalize(title).getMessage()).isEqualTo("字段超长");

        SyncItemDto text = validRaw();
        text.text = "长".repeat(5001);
        assertThat(normalize(text).getMessage()).isEqualTo("字段超长");

        SyncItemDto desc = validRaw();
        desc.desc = "长".repeat(10001);
        assertThat(normalize(desc).getMessage()).isEqualTo("字段超长");
    }

    /** type==null 短路：非"todo"才拒，null 照常落 todo */
    @Test
    void normalize_typeNull_passesThroughAsTodo() {
        SyncItemDto it = validRaw();
        it.type = null;
        assertThat(service.normalize(it).type).isEqualTo("todo");
    }

    /** time null 与合法值（HH:mm）短路放行：仅非空且不合法才拒 */
    @Test
    void normalize_timeNullOrValid_passes() {
        SyncItemDto nullTime = validRaw();
        nullTime.time = null;
        SyncItemDto out = service.normalize(nullTime);
        assertThat(out.time).isEmpty();

        SyncItemDto validTime = validRaw();
        validTime.time = "08:30";
        assertThat(service.normalize(validTime).time).isEqualTo("08:30");
    }

    /** clampUpdatedAt 不触发分支：≤now+5min 原样放行（边界值不收编），超过才收编 */
    @Test
    void clampUpdatedAt_withinToleranceNotClamped() {
        long now = System.currentTimeMillis();
        assertThat(SyncService.clampUpdatedAt(now, now)).isEqualTo(now);
        assertThat(SyncService.clampUpdatedAt(now + 5 * 60 * 1000L, now)).isEqualTo(now + 5 * 60 * 1000L);
        // 触发分支对照：晚 5min+1ms 按服务器时间收编
        assertThat(SyncService.clampUpdatedAt(now + 5 * 60 * 1000L + 1, now)).isEqualTo(now);
    }
}
