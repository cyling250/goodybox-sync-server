package com.goodybox.sync.webdemo;

import com.goodybox.sync.auth.AuthService;
import com.goodybox.sync.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WebDemoControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AppProperties appProperties;

    @Autowired
    private AuthService authService;

    @TempDir
    Path tempDir;

    private Path stateFile;

    @BeforeEach
    void setup() throws Exception {
        Files.writeString(tempDir.resolve("index.html"),
                "<!doctype html><html><body><h1>GAH 管家</h1><script>console.log('ok');</script></body></html>",
                StandardCharsets.UTF_8);
        stateFile = tempDir.resolve(".demo-until");
        appProperties.setWebDemoDir(tempDir.toString());
        appProperties.setWebDemoStateFile(stateFile.toString());
    }

    @Test
    void closedByDefaultReturns404WithoutAuthLeak() throws Exception {
        Files.deleteIfExists(stateFile);
        mockMvc.perform(get("/demo"))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist(HttpHeaders.WWW_AUTHENTICATE));
    }

    @Test
    void expiredWindowReturns404() throws Exception {
        Files.writeString(stateFile, String.valueOf(System.currentTimeMillis() - 1000), StandardCharsets.UTF_8);
        mockMvc.perform(get("/demo"))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist(HttpHeaders.WWW_AUTHENTICATE));
    }

    @Test
    void openWindowRequiresValidScryptBasicAuth() throws Exception {
        appProperties.setInvites("demo-test-invite");
        try {
            authService.register("demo_user_1", "StrongPass!2026#XYZ", "demo-test-invite", "test-dev");
        } catch (Exception ignored) {
            // 已注册则复用
        }
        appProperties.setInvites("");
        Files.writeString(stateFile, String.valueOf(System.currentTimeMillis() + 60_000), StandardCharsets.UTF_8);

        // 无凭据 → 401 Basic
        mockMvc.perform(get("/demo"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("Basic")));

        // 错密码 → 401
        String bad = "Basic " + Base64.getEncoder().encodeToString("demo_user_1:WrongPass".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(get("/demo").header(HttpHeaders.AUTHORIZATION, bad))
                .andExpect(status().isUnauthorized());

        // 正确强密码 → 200 HTML + CSP + no-store + 演示垫片
        String good = "Basic " + Base64.getEncoder().encodeToString("demo_user_1:StrongPass!2026#XYZ".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(get("/demo").header(HttpHeaders.AUTHORIZATION, good))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(header().string("Content-Security-Policy", containsString("connect-src 'none'")))
                .andExpect(content().string(containsString("GAH 管家")))
                .andExpect(content().string(containsString("DEMO_DATA")));
    }
}
