package com.goodybox.sync.update;

/**
 * 自托管热更新清单 DTO（桌面端 / Android 移动端共用，纯 JSON API 无网页）。
 */
public class UpdateManifestDto {
    public String platform;
    public String version;
    public int versionCode;
    public String filename;
    public String sha256;
    public long size;
    public String notes;
    public String publishedAt;
    public String downloadPath;
}
