package com.goodybox.sync.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.goodybox.sync.dal.dataobject.LoginLogDO;
import com.goodybox.sync.dal.mapper.LoginLogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 登录日志 BO（设计 §3.1：学 yudao system_login_log 精神，一张表的最小审计）。
 * 审计旁路：record 全程 try/catch，写失败只 warn，绝不影响业务主流程；
 * REQUIRES_NEW 独立事务提交——注册/改密/登出的业务事务回滚时（失败恰恰发生
 * 在回滚场景），失败审计行不受外层回滚牵连，仍落库。
 */
@Service
public class LoginLogService {

    private static final Logger log = LoggerFactory.getLogger(LoginLogService.class);

    /** 登录日志保留天数（设计 §3.1 口径：个人规模保留 90 天），一期不做配置项 */
    private static final int LOGIN_LOG_KEEP_DAYS = 90;

    private final LoginLogMapper loginLogMapper;

    public LoginLogService(LoginLogMapper loginLogMapper) {
        this.loginLogMapper = loginLogMapper;
    }

    /** 旁路记一条审计（username/ip 防畸形：null→空串、trim、截 32，防畸形输入打爆日志表） */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String username, String ip, String result) {
        try {
            LoginLogDO row = new LoginLogDO();
            row.setUsername(sanitize(username));
            row.setIp(ip == null ? "" : ip.trim());
            row.setResult(result);
            row.setCreatedAt(System.currentTimeMillis());
            loginLogMapper.insert(row);
        } catch (Exception e) {
            // 审计旁路：写失败不影响业务
            log.warn("login_log 写入失败（旁路忽略）result={}", result, e);
        }
    }

    /** 物理清除超过保留期的登录日志（与墓碑清扫同拍；旁路：失败仅告警） */
    public void sweepLoginLogs() {
        try {
            long cutoff = System.currentTimeMillis()
                    - LOGIN_LOG_KEEP_DAYS * 24L * 60L * 60L * 1000L;
            int removed = loginLogMapper.delete(Wrappers.<LoginLogDO>lambdaQuery()
                    .lt(LoginLogDO::getCreatedAt, cutoff));
            if (removed > 0) {
                log.info("login_log_swept removed={}", removed);
            }
        } catch (Exception e) {
            log.warn("login_log 清扫失败（旁路忽略）", e);
        }
    }

    private static String sanitize(String username) {
        String s = username == null ? "" : username.trim();
        return s.length() > 32 ? s.substring(0, 32) : s;
    }
}
