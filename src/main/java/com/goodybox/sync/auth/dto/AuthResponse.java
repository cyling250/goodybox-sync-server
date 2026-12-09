package com.goodybox.sync.auth.dto;

/** 账号端点成功响应：登录/注册/改密统一返回新 token 与设备 id（协议 §2） */
public record AuthResponse(String token, Long deviceId) {
}
