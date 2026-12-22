package com.goodybox.sync;

import com.goodybox.sync.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 自托管热更新 API 集成测试：验证鉴权门禁、清单返回、二进制下载、SHA256 响应头与路径遍历拦截。
 */
class UpdateApiTest extends AbstractApiTest {

    @Autowired
    private AppProperties appProperties;

    @TempDir
    Path tempUpdatesDir;

    @Test
    void unauthenticatedRequestsAreRejected() {
        ResponseEntity<Map> r = api("GET", "/api/v1/updates/latest?platform=windows", null, null);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(r.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(r.getHeaders().getFirst("X-Frame-Options")).isEqualTo("DENY");
        assertThat(r.getHeaders().getFirst("Referrer-Policy")).isEqualTo("no-referrer");
    }

    @Test
    void authenticatedManifestAndDownloadWorkAndBlockInvalidPlatform() throws Exception {
        String prevDir = appProperties.getUpdatesDir();
        appProperties.setUpdatesDir(tempUpdatesDir.toString());
        try {
            String token = register("upduser", "dev-1");

            // 非法平台 400
            ResponseEntity<Map> badPlat = api("GET", "/api/v1/updates/latest?platform=macos", token, null);
            assertThat(badPlat.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

            // 无清单 404
            ResponseEntity<Map> empty = api("GET", "/api/v1/updates/latest?platform=android", token, null);
            assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

            // 写入热更新产物与清单（无需重启服务端即可立即可见）
            Path androidDir = tempUpdatesDir.resolve("android");
            Files.createDirectories(androidDir);
            byte[] payload = "fake-apk-binary-payload".getBytes(StandardCharsets.UTF_8);
            Files.write(androidDir.resolve("GoodyBox-0.8.1.apk"), payload);
            Files.writeString(androidDir.resolve("manifest.json"), """
                    {
                      "version": "0.8.1",
                      "versionCode": 3,
                      "filename": "GoodyBox-0.8.1.apk",
                      "sha256": "abc123def456",
                      "notes": "热更新测试版本",
                      "publishedAt": "2026-12-21T22:00:00+08:00"
                    }
                    """);

            ResponseEntity<Map> latest = api("GET", "/api/v1/updates/latest?platform=android", token, null);
            assertThat(latest.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(latest.getBody()).containsEntry("version", "0.8.1");
            assertThat(latest.getBody()).containsEntry("versionCode", 3);
            assertThat(latest.getBody()).containsEntry("downloadPath", "/api/v1/updates/download/android/GoodyBox-0.8.1.apk");
            assertThat(latest.getBody()).containsEntry("size", payload.length);

            // 下载二进制并校验 SHA256 头
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(token);
            ResponseEntity<byte[]> dl = http.exchange(
                    "/api/v1/updates/download/android/GoodyBox-0.8.1.apk",
                    HttpMethod.GET,
                    new HttpEntity<>(headers),
                    byte[].class);
            assertThat(dl.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(dl.getBody()).isEqualTo(payload);
            assertThat(dl.getHeaders().getFirst("X-Update-SHA256")).isEqualTo("abc123def456");

            // 非法文件名（路径穿越）被拦截
            ResponseEntity<byte[]> badName = http.exchange(
                    "/api/v1/updates/download/android/..manifest.json",
                    HttpMethod.GET,
                    new HttpEntity<>(headers),
                    byte[].class);
            assertThat(badName.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        } finally {
            appProperties.setUpdatesDir(prevDir);
        }
    }
}
