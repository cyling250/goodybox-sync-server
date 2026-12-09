package com.goodybox.sync.auth.dto;

import jakarta.validation.constraints.NotBlank;

/** POST /api/v1/auth/register 请求体（协议 §2） */
public class RegisterRequest {

    @NotBlank
    public String username;
    @NotBlank
    public String password;
    public String invite = "";
    public String deviceName = "";
}
