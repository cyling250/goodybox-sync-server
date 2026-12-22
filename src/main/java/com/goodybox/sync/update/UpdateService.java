package com.goodybox.sync.update;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.goodybox.sync.common.ApiException;
import com.goodybox.sync.config.AppProperties;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 自托管热更新服务：每次请求按需读取磁盘 manifest.json，
 * 运维侧替换安装包与清单即可即时生效，无需重启服务端。
 */
@Service
public class UpdateService {

    private static final Set<String> ALLOWED_PLATFORMS = Set.of("windows", "android");
    private static final Pattern SAFE_FILENAME = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

    private final AppProperties properties;
    private final ObjectMapper objectMapper;

    public UpdateService(AppProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public UpdateManifestDto latest(String platformRaw) {
        String platform = normalizePlatform(platformRaw);
        Path platformDir = platformDir(platform);
        Path manifestPath = platformDir.resolve("manifest.json");
        if (!Files.isRegularFile(manifestPath)) {
            throw ApiException.notFound("暂无可用更新");
        }
        UpdateManifestDto dto;
        try {
            dto = objectMapper.readValue(manifestPath.toFile(), UpdateManifestDto.class);
        } catch (IOException e) {
            throw ApiException.notFound("更新清单读取失败");
        }
        if (dto == null || dto.version == null || dto.version.isBlank()
                || dto.filename == null || !isSafeFilename(dto.filename)) {
            throw ApiException.notFound("更新清单无效");
        }
        Path artifact = resolveArtifact(platform, dto.filename);
        if (!Files.isRegularFile(artifact)) {
            throw ApiException.notFound("更新安装包不存在");
        }
        try {
            dto.size = Files.size(artifact);
        } catch (IOException ignored) {
            // 保留清单内 size
        }
        dto.platform = platform;
        dto.downloadPath = "/api/v1/updates/download/" + platform + "/" + dto.filename;
        if (dto.notes == null) {
            dto.notes = "";
        }
        if (dto.sha256 == null) {
            dto.sha256 = "";
        }
        if (dto.publishedAt == null) {
            dto.publishedAt = "";
        }
        return dto;
    }

    public Path resolveDownloadFile(String platformRaw, String filename) {
        String platform = normalizePlatform(platformRaw);
        if (!isSafeFilename(filename)) {
            throw ApiException.badRequest("文件名非法");
        }
        Path file = resolveArtifact(platform, filename);
        if (!Files.isRegularFile(file)) {
            throw ApiException.notFound("更新包不存在");
        }
        return file;
    }

    public String manifestSha256IfMatches(String platformRaw, String filename) {
        try {
            UpdateManifestDto m = latest(platformRaw);
            if (filename.equals(m.filename) && m.sha256 != null) {
                return m.sha256;
            }
        } catch (ApiException ignored) {
            // 非当前清单文件不附带摘要头
        }
        return "";
    }

    private String normalizePlatform(String raw) {
        String p = raw == null ? "" : raw.trim().toLowerCase();
        if (!ALLOWED_PLATFORMS.contains(p)) {
            throw ApiException.badRequest("不支持的平台（仅支持 windows / android）");
        }
        return p;
    }

    private boolean isSafeFilename(String name) {
        return name != null && !name.contains("..") && SAFE_FILENAME.matcher(name).matches();
    }

    private Path platformDir(String platform) {
        return Path.of(properties.getUpdatesDir()).toAbsolutePath().normalize().resolve(platform).normalize();
    }

    private Path resolveArtifact(String platform, String filename) {
        Path dir = platformDir(platform);
        Path target = dir.resolve(filename).normalize();
        if (!target.startsWith(dir)) {
            throw ApiException.badRequest("路径越界");
        }
        return target;
    }
}
