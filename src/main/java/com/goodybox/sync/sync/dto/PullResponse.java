package com.goodybox.sync.sync.dto;

import java.util.List;

/** GET /api/v1/sync/pull 响应（协议 §4.1） */
public record PullResponse(List<SyncItemDto> changes, long cursor) {
}
