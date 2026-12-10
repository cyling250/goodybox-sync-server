package com.goodybox.sync.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * 登录审计日志 DO（login_logs 表，设计 §3.1：一张表的最小审计）：
 * 注册/登录/登出/改密与限速拒绝全量留痕，result 取值见 LoginLogResult，
 * 保留 90 天由 LoginLogService.sweepLoginLogs 清扫。单自增主键，@TableId(AUTO)。
 */
@TableName("login_logs")
public class LoginLogDO {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String username;
    private String ip;
    /** 结果枚举：LoginLogResult 常量 */
    private String result;
    private Long createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getIp() {
        return ip;
    }

    public void setIp(String ip) {
        this.ip = ip;
    }

    public String getResult() {
        return result;
    }

    public void setResult(String result) {
        this.result = result;
    }

    public Long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Long createdAt) {
        this.createdAt = createdAt;
    }
}
