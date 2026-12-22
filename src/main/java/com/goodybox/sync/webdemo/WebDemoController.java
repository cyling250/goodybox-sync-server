package com.goodybox.sync.webdemo;

import com.goodybox.sync.auth.LoginLogResult;
import com.goodybox.sync.auth.LoginLogService;
import com.goodybox.sync.common.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

/**
 * 复用热更新 HTTPS 端口的预埋网页展示入口（/demo）：
 * - 未开启展示窗口时一律静默返回 404，不发出 WWW-Authenticate 也不暴露页面存在；
 * - 临时开启展示窗口后，强校验 SCrypt 加密强密码用户 + 失败限速（429）+ 严格 CSP。
 */
@RestController
public class WebDemoController {

    private static final String DEMO_CSP =
            "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
            "img-src 'self' data:; connect-src 'none'; frame-ancestors 'none'; base-uri 'none'";

    private final WebDemoService webDemoService;
    private final RateLimiter rateLimiter;
    private final LoginLogService loginLogService;

    public WebDemoController(WebDemoService webDemoService, RateLimiter rateLimiter, LoginLogService loginLogService) {
        this.webDemoService = webDemoService;
        this.rateLimiter = rateLimiter;
        this.loginLogService = loginLogService;
    }

    @GetMapping({"/demo", "/demo/"})
    public ResponseEntity<String> demo(HttpServletRequest request) throws IOException {
        // 默认关闭：不泄露 401/Basic Realm，对公网扫描完全透明（404）
        if (!webDemoService.isDemoOpen()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        String ip = request.getRemoteAddr();
        String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (auth == null || auth.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"GoodyBox Console\", charset=\"UTF-8\"")
                    .build();
        }
        if (!webDemoService.verifyBasicAuth(auth, ip)) {
            if (!rateLimiter.allow("demo:" + ip, System.currentTimeMillis())) {
                loginLogService.record("", ip, LoginLogResult.RATE_LIMITED);
                return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                        .cacheControl(CacheControl.noStore())
                        .contentType(MediaType.TEXT_PLAIN)
                        .body("Too Many Requests");
            }
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"GoodyBox Console\", charset=\"UTF-8\"")
                    .build();
        }
        String html = webDemoService.renderDemoHtml();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("Pragma", "no-cache")
                .header("Content-Security-Policy", DEMO_CSP)
                .contentType(new MediaType("text", "html", java.nio.charset.StandardCharsets.UTF_8))
                .body(html);
    }
}
