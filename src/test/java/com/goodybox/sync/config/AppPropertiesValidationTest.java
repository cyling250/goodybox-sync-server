package com.goodybox.sync.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AppProperties 启动期硬校验（@Validated + JSR-303，@ConfigurationPropertiesScan 绑定即校验）。
 *
 * <p>为什么必须"启动失败"而不是"启动后告警"：三项参数被误配成 0 的后果都是静默毁数据/
 * 全瘫——tombstoneKeepDays=0 会让启动清扫以 cutoff=now 物理清除全部墓碑（未拉取的删除
 * 在对端永久丢失）、authRateLimit=0 让 /auth/* 首个请求即 429、longPollTimeoutMs=0 让
 * DeferredResult 构造抛 IllegalArgumentException（/sync/wait 每请求 500）。
 *
 * <p>只起"配置绑定"这一层（ApplicationContextRunner + @EnableConfigurationProperties），
 * 与集成层 @SpringBootTest 互补：不依赖 DB/端口，且能精确断言失败原因与属性名。
 * 注意 ApplicationContextRunner 在 run 回调结束后即关闭上下文，故全部断言写在回调内。
 */
class AppPropertiesValidationTest {

    /** 只注册配置绑定基础设施，不起 Web/数据源（校验发生在 @ConfigurationProperties bean 创建时） */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AppProperties.class)
    static class PropertiesOnlyConfiguration {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesOnlyConfiguration.class);

    /** 取整条 cause 链的类名+消息（可读性实证：属性名与违例原因都得在里面） */
    private static String describe(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) {
            text.append(t.getClass().getName()).append(": ").append(t.getMessage()).append('\n');
        }
        return text.toString();
    }

    /** 断言"带这些属性启动失败"，返回整条失败信息文本 */
    private String failureText(String... propertyValues) {
        AtomicReference<String> text = new AtomicReference<>();
        runner.withPropertyValues(propertyValues).run(context -> {
            assertThat(context).hasFailed();
            text.set(describe(context.getStartupFailure()));
        });
        return text.get();
    }

    /** 缺省值（90/10/25000/空邀请码）合法：上下文正常启动，默认值原样绑定 */
    @Test
    void defaults_bindAndStart() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            AppProperties props = context.getBean(AppProperties.class);
            assertThat(props.getTombstoneKeepDays()).isEqualTo(90);
            assertThat(props.getAuthRateLimit()).isEqualTo(10);
            assertThat(props.getLongPollTimeoutMs()).isEqualTo(25_000L);
            assertThat(props.getInvites()).isEmpty();
        });
    }

    /** 下界恰为合法值（1/1/1000）不被误伤：校验是"下界"而非"必须大于默认值" */
    @Test
    void lowerBounds_accepted() {
        runner.withPropertyValues(
                        "app.tombstone-keep-days=1",
                        "app.auth-rate-limit=1",
                        "app.long-poll-timeout-ms=1000")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AppProperties props = context.getBean(AppProperties.class);
                    assertThat(props.getTombstoneKeepDays()).isEqualTo(1);
                    assertThat(props.getAuthRateLimit()).isEqualTo(1);
                    assertThat(props.getLongPollTimeoutMs()).isEqualTo(1000L);
                });
    }

    /** tombstoneKeepDays=0（数据丢失级误配）→ 上下文启动失败，报错点名该属性 */
    @Test
    void tombstoneKeepDaysZero_failsStartup() {
        assertThat(failureText("app.tombstone-keep-days=0"))
                .contains("tombstone-keep-days", "tombstoneKeepDays 必须 ≥1", "墓碑");
    }

    /** tombstoneKeepDays 负数同样拦下（负数会让 cutoff 落在未来，破坏力更大） */
    @Test
    void tombstoneKeepDaysNegative_failsStartup() {
        assertThat(failureText("app.tombstone-keep-days=-30"))
                .contains("tombstone-keep-days", "tombstoneKeepDays 必须 ≥1");
    }

    /** authRateLimit=0（/auth/* 首请求即 429）→ 上下文启动失败 */
    @Test
    void authRateLimitZero_failsStartup() {
        assertThat(failureText("app.auth-rate-limit=0"))
                .contains("auth-rate-limit", "authRateLimit 必须 ≥1", "429");
    }

    /** longPollTimeoutMs=0（DeferredResult 构造抛 IAE）→ 上下文启动失败 */
    @Test
    void longPollTimeoutMsZero_failsStartup() {
        assertThat(failureText("app.long-poll-timeout-ms=0"))
                .contains("long-poll-timeout-ms", "longPollTimeoutMs 必须 ≥1000", "/sync/wait");
    }

    /** 邀请码超长（>4096）→ 上下文启动失败；恰好 4096 通过（防超长注入的边界） */
    @Test
    void invitesOver4096_failsStartup_boundaryKept() {
        assertThat(failureText("app.invites=" + "I".repeat(4097)))
                .contains("invites", "长度上限 4096");

        runner.withPropertyValues("app.invites=" + "I".repeat(4096)).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(AppProperties.class).getInvites()).hasSize(4096);
        });
    }
}
