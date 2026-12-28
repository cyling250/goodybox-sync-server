package com.goodybox.sync.sync.dto;

import java.util.List;

/** push 响应：applied 与请求 items 一一对应（协议 §4.2；serverTime 为 v1.3.1 增补可选字段） */
public record PushResponse(List<Boolean> applied, long cursor, long serverTime) {
}
