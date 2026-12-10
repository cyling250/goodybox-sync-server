package com.goodybox.sync.auth;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 凭据原语纯单测（无 Spring）：verifyPassword 遇畸形存储哈希一律判不匹配
 * （返回 false，不抛异常——登录端点不得因脏数据 500）；hashPassword 正常往返。
 */
class CredentialsTest {

    @Test
    void verifyPassword_malformedStoredHash_returnsFalseNotThrow() {
        // 截断的合法格式哈希（前缀还在、盐/派生段残缺）
        String truncated = Credentials.hashPassword("password123");
        truncated = truncated.substring(0, truncated.length() / 2);
        for (String bad : List.of("not-a-scrypt-hash", "", truncated)) {
            assertThat(Credentials.verifyPassword("password123", bad))
                    .as("stored=%s", bad).isFalse();
        }
    }

    @Test
    void hashPassword_roundTrip() {
        String h = Credentials.hashPassword("password123");
        assertThat(h).isNotEqualTo("password123");
        assertThat(Credentials.verifyPassword("password123", h)).isTrue();
        assertThat(Credentials.verifyPassword("wrong-password", h)).isFalse();
    }
}
