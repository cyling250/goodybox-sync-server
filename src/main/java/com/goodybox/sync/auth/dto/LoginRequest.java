package com.goodybox.sync.auth.dto;

import jakarta.validation.constraints.NotBlank;

/** POST /api/v1/auth/login 请求体（协议 §2） */
public class LoginRequest {

    @NotBlank
    public String username;
    @NotBlank
    public String password;
    public String deviceName = "";
}
