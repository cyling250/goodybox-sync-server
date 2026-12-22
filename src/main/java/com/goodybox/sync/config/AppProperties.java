package com.goodybox.sync.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 应用配置（环境变量注入，凭据零硬编码——需求书 §5.3/§9 纪律）。
 */
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    /** 邀请码白名单（逗号分隔；空 = 注册关闭，防公网扫描） */
    private String invites = "";

    /** 墓碑保留天数（到期物理清除，协议 §4.1） */
    private int tombstoneKeepDays = 90;

    /** /auth/* 每 IP 每分钟限速 */
    private int authRateLimit = 10;

    /** 长轮询挂起时长（毫秒，协议 /sync/wait） */
    private long longPollTimeoutMs = 25_000;

    /** 自托管热更新目录（按 platform 子目录放 manifest.json 与安装包，热读取免重启） */
    private String updatesDir = "./updates";

    /** 预埋网页静态目录（仅在限时展示开关开启时经 Basic Auth 提供，默认关闭返 404） */
    private String webDemoDir = "";

    /** 限时展示开关文件路径（内容为毫秒时间戳，缺失/过期一律 404，热读取免重启） */
    private String webDemoStateFile = "";

    public String getInvites() {
        return invites;
    }

    public void setInvites(String invites) {
        this.invites = invites;
    }

    /** 邀请码拆分为白名单（空串 = 关闭注册） */
    public java.util.List<String> inviteList() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String s : invites.split(",")) {
            String t = s.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    public int getTombstoneKeepDays() {
        return tombstoneKeepDays;
    }

    public void setTombstoneKeepDays(int tombstoneKeepDays) {
        this.tombstoneKeepDays = tombstoneKeepDays;
    }

    public int getAuthRateLimit() {
        return authRateLimit;
    }

    public void setAuthRateLimit(int authRateLimit) {
        this.authRateLimit = authRateLimit;
    }

    public long getLongPollTimeoutMs() {
        return longPollTimeoutMs;
    }

    public void setLongPollTimeoutMs(long longPollTimeoutMs) {
        this.longPollTimeoutMs = longPollTimeoutMs;
    }

    public String getUpdatesDir() {
        return updatesDir;
    }

    public void setUpdatesDir(String updatesDir) {
        this.updatesDir = updatesDir;
    }

    public String getWebDemoDir() {
        return webDemoDir;
    }

    public void setWebDemoDir(String webDemoDir) {
        this.webDemoDir = webDemoDir;
    }

    public String getWebDemoStateFile() {
        return webDemoStateFile;
    }

    public void setWebDemoStateFile(String webDemoStateFile) {
        this.webDemoStateFile = webDemoStateFile;
    }
}
