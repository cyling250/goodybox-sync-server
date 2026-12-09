package com.goodybox.sync.auth.dto;

/** GET /api/v1/devices 列表项（协议 §2） */
public record DeviceDto(Long id, String name, Long lastSeen) {
}
