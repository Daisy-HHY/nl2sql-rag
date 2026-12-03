package com.gdufe.nl2sql.module.auth;

import jakarta.validation.constraints.NotBlank;

public final class AuthModels {

    private AuthModels() {}

    public record UserProfile(Long id, String username, String displayName, String role) {}

    public record LoginRequest(
            @NotBlank(message = "账号不能为空") String username,
            @NotBlank(message = "密码不能为空") String password
    ) {}

    public record LoginResponse(String token, UserProfile user) {}
}
