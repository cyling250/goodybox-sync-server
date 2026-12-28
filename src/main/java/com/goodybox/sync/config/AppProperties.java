package com.goodybox.sync.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 应用配置（环境变量注入，凭据零硬编码——需求书 §5.3/§9 纪律）。
 *
 * <p>启动期硬校验（类上 @Validated：ConfigurationPropertiesBinder 绑定即跑 JSR-303，
 * 不通过则上下文启动失败）——下面三项被误配成 0 的后果都是"服务看着起来了、
 * 数据静默毁掉或功能全瘫"，宁可起不来也不带病运行：
 * <ul>
 *   <li>tombstoneKeepDays=0：cutoff 退化为 now，启动即物理清除全部墓碑，
 *       对端尚未拉取的删除永久丢失（数据丢失级）；</li>
 *   <li>authRateLimit=0：/auth/* 首个请求即 429，注册/登录通道全瘫；</li>
 *   <li>longPollTimeoutMs=0：DeferredResult 构造抛 IllegalArgumentException，
 *       /sync/wait 每请求 500（长轮询全废）。</li>
 * </ul>
 */
@Validated
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    /**
     * 邀请码白名单（逗号分隔；空 = 注册关闭，防公网扫描）；@Size 上限防超长注入。
     * message 写成自述式：报错直接说明"为什么不允许"，运维不必回查代码。
     */
    @Size(max = 4096, message = "invites 长度上限 4096")
    private String invites = "";

    /** 墓碑保留天数（到期物理清除，协议 §4.1）；0 会让清扫退化为清空全部墓碑 */
    @Min(value = 1, message = "tombstoneKeepDays 必须 ≥1：0 会让墓碑清扫 cutoff 退化为 now，启动即清理全部墓碑，"
            + "对端尚未拉取的删除永久丢失")
    private int tombstoneKeepDays = 90;

    /** /auth/* 每 IP 每分钟限速；0 会让登录接口首请求即 429 */
    @Min(value = 1, message = "authRateLimit 必须 ≥1：0 会让 /auth/* 首个请求即 429，注册与登录通道全瘫")
    private int authRateLimit = 10;

    /** 长轮询挂起时长（毫秒，协议 /sync/wait）；0 会让 DeferredResult 构造直接抛异常 */
    @Min(value = 1000, message = "longPollTimeoutMs 必须 ≥1000：0 会让 DeferredResult 构造抛 "
            + "IllegalArgumentException，/sync/wait 每请求 500")
    private long longPollTimeoutMs = 25_000;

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
}
