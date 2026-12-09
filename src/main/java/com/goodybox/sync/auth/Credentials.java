package com.goodybox.sync.auth;

import org.springframework.security.crypto.scrypt.SCryptPasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * 凭据原语（协议 §2，与 Node 版语义连续）：
 * 密码 scrypt（随机盐 16B / 派生 64B）；token = SecureRandom 32B hex，只存
 * SHA-256 哈希；哈希比较用常量时间 MessageDigest.isEqual。
 */
public final class Credentials {

    private static final SecureRandom RANDOM = new SecureRandom();
    // 与 Node 参照实现同参：N=16384, r=8, p=1, 派生 64B, 盐 16B
    private static final SCryptPasswordEncoder ENCODER =
            new SCryptPasswordEncoder(16384, 8, 1, 64, 16);

    private Credentials() {
    }

    public static String hashPassword(String password) {
        return ENCODER.encode(password);
    }

    public static boolean verifyPassword(String password, String stored) {
        try {
            return ENCODER.matches(password, stored);
        } catch (IllegalArgumentException e) {
            return false; // 哈希串畸形一律判不匹配
        }
    }

    public static String newToken() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    public static String tokenHash(String token) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
