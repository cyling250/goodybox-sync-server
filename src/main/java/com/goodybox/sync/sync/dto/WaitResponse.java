package com.goodybox.sync.sync.dto;

/** GET /api/v1/sync/wait 长轮询响应：返回当前账号级游标（协议 v1.3 §4.4） */
public record WaitResponse(long cursor) {
}
