package com.goodybox.sync.auth.dto;

import jakarta.validation.constraints.NotBlank;

/** POST /api/v1/auth/password 请求体（协议 §2） */
public class PasswordRequest {

    @NotBlank
    public String oldPassword;
    @NotBlank
    public String newPassword;
}
