package com.goodybox.sync.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * prod 启动 TLS 自检：server.ssl.enabled=false 时打一条 WARN（不阻断启动）。
 * 为什么只提醒不 fail-fast：内网直连、反代终止 TLS 等拓扑下明文是部署方的有意
 * 选择，服务端无权替其判死；但 Bearer token 明文过网的风险必须留痕到日志。
 */
@Component
@Profile("prod")
public class ProdTlsWarn {

    private static final Logger log = LoggerFactory.getLogger(ProdTlsWarn.class);

    private final boolean tlsEnabled;

    public ProdTlsWarn(@Value("${server.ssl.enabled:false}") boolean tlsEnabled) {
        this.tlsEnabled = tlsEnabled;
    }

    /** ApplicationReady 时点自检：环境变量解析已定型，提示文案带部署手册指引 */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!tlsEnabled) {
            log.warn("TLS 未启用，Bearer token 将以明文 HTTP 传输——生产环境应配置 "
                    + "GOODYBOX_SYNC_TLS_ENABLED=true 并提供 GOODYBOX_SYNC_TLS_CERT / "
                    + "GOODYBOX_SYNC_TLS_KEY（见 docs/deploy.md §4）");
        }
    }
}
