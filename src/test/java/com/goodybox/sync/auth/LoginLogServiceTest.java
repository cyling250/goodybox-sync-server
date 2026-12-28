package com.goodybox.sync.auth;

import com.goodybox.sync.dal.dataobject.LoginLogDO;
import com.goodybox.sync.dal.mapper.LoginLogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * LoginLogService 直调纯单测（无 Spring 上下文，mock mapper）：
 * record 的畸形输入消毒面——ip null、username null、>32 截断（纯函数直调即可全覆盖）。
 */
class LoginLogServiceTest {

    private LoginLogMapper mapper;
    private LoginLogService service;

    @BeforeEach
    void setUp() {
        mapper = mock(LoginLogMapper.class);
        service = new LoginLogService(mapper);
    }

    private LoginLogDO lastRow() {
        ArgumentCaptor<LoginLogDO> captor = ArgumentCaptor.forClass(LoginLogDO.class);
        verify(mapper, atLeastOnce()).insert(captor.capture());
        var rows = captor.getAllValues();
        assertThat(rows).isNotEmpty();
        return rows.get(rows.size() - 1);
    }

    /** record 传 null ip / null username：消毒为空串落行，不抛异常 */
    @Test
    void record_nullIpAndUsername_sanitizedToEmpty() {
        service.record(null, null, LoginLogResult.SUCCESS);
        LoginLogDO row = lastRow();
        assertThat(row.getUsername()).isEmpty();
        assertThat(row.getIp()).isEmpty();
        assertThat(row.getResult()).isEqualTo(LoginLogResult.SUCCESS);
        assertThat(row.getCreatedAt()).isPositive();
    }

    /** 非空输入 trim：username 与 ip 均去首尾空白 */
    @Test
    void record_trimsUsernameAndIp() {
        service.record("  bob  ", "  1.2.3.4  ", LoginLogResult.WRONG_PASSWORD);
        LoginLogDO row = lastRow();
        assertThat(row.getUsername()).isEqualTo("bob");
        assertThat(row.getIp()).isEqualTo("1.2.3.4");
    }

    /** username >32 截断：35 字符存前 32（防畸形输入打爆日志表）；边界 32 原样保留 */
    @Test
    void record_usernameOver32Truncated_boundaryKept() {
        service.record("u".repeat(35), "1.2.3.4", LoginLogResult.SUCCESS);
        assertThat(lastRow().getUsername()).hasSize(32);

        service.record("u".repeat(32), "1.2.3.4", LoginLogResult.SUCCESS);
        assertThat(lastRow().getUsername()).hasSize(32);
    }
}
