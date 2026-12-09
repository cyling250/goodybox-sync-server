package com.goodybox.sync.sync.dto;

import java.util.List;

/** POST /api/v1/sync/push：请求 {items} 与响应 {applied, cursor}（协议 §4.2） */
public record PushRequest(List<SyncItemDto> items) {
}
