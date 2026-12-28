package com.goodybox.sync.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ProdTlsWarn 纯单测（无 Spring 上下文）：logback ListAppender 捕获本类 logger，
 * 断言"未启用即 WARN、启用即静默"两分支。@Profile("prod") 的装配面不在此测
 * （prod 上下文需 MySQL 环境变量，集成层不便起）。
 */
class ProdTlsWarnTest {

    private java.util.List<ILoggingEvent> capture(java.lang.Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(ProdTlsWarn.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
            return appender.list;
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void tlsDisabled_warnsPlainTextOnReady() {
        java.util.List<ILoggingEvent> events = capture(() -> new ProdTlsWarn(false).onReady());
        assertThat(events).hasSize(1);
        assertThat(events.get(0).getLevel()).isEqualTo(Level.WARN);
        assertThat(events.get(0).getFormattedMessage()).contains("TLS 未启用", "明文", "GOODYBOX_SYNC_TLS_ENABLED");
    }

    @Test
    void tlsEnabled_silent() {
        java.util.List<ILoggingEvent> events = capture(() -> new ProdTlsWarn(true).onReady());
        assertThat(events).isEmpty();
    }
}
