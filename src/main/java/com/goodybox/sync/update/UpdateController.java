package com.goodybox.sync.update;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;

/**
 * 自托管热更新端点（受 /api/v1/** Bearer AuthInterceptor 鉴权保护，
 * 未登录扫描流量统一 401 拒止，不暴露任何公开页面或安装包）。
 */
@RestController
@RequestMapping("/api/v1/updates")
public class UpdateController {

    private final UpdateService updateService;

    public UpdateController(UpdateService updateService) {
        this.updateService = updateService;
    }

    @GetMapping("/latest")
    public UpdateManifestDto latest(@RequestParam("platform") String platform) {
        return updateService.latest(platform);
    }

    @GetMapping("/download/{platform}/{filename}")
    public ResponseEntity<Resource> download(
            @PathVariable("platform") String platform,
            @PathVariable("filename") String filename) {
        Path file = updateService.resolveDownloadFile(platform, filename);
        String sha256 = updateService.manifestSha256IfMatches(platform, filename);
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.getFileName() + "\"");
        if (!sha256.isEmpty()) {
            builder.header("X-Update-SHA256", sha256);
        }
        return builder.body(new FileSystemResource(file));
    }
}
