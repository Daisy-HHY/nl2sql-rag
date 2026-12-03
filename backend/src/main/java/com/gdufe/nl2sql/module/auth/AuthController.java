package com.gdufe.nl2sql.module.auth;

import com.gdufe.nl2sql.common.ApiException;
import com.gdufe.nl2sql.common.ApiResult;
import com.gdufe.nl2sql.module.auth.AuthModels.LoginRequest;
import com.gdufe.nl2sql.module.auth.AuthModels.LoginResponse;
import com.gdufe.nl2sql.module.auth.AuthModels.UserProfile;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final JdbcClient jdbcClient;
    private final JwtTokenService jwtTokenService;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthController(JdbcClient jdbcClient, JwtTokenService jwtTokenService) {
        this.jdbcClient = jdbcClient;
        this.jwtTokenService = jwtTokenService;
    }

    private record DbUserRow(Long id, String username, String passwordHash, String displayName, String role, int status) {}

    @PostMapping("/login")
    public ApiResult<LoginResponse> login(@Valid @RequestBody LoginRequest req) {
        DbUserRow row = jdbcClient.sql("""
                        SELECT id, username, password_hash, display_name, role, status
                        FROM sys_user
                        WHERE username = :username
                        """)
                .param("username", req.username().trim())
                .query((rs, rowNum) -> new DbUserRow(
                        rs.getLong("id"),
                        rs.getString("username"),
                        rs.getString("password_hash"),
                        rs.getString("display_name"),
                        rs.getString("role"),
                        rs.getInt("status")
                ))
                .optional()
                .orElseThrow(() -> ApiException.unauthorized("账号或密码错误"));

        if (row.status() != 1) {
            throw ApiException.forbidden("该账号已被禁用");
        }
        if (!passwordEncoder.matches(req.password(), row.passwordHash())) {
            throw ApiException.unauthorized("账号或密码错误");
        }
        UserProfile profile = new UserProfile(row.id(), row.username(), row.displayName(), row.role());
        String token = jwtTokenService.issueToken(profile);
        return ApiResult.ok(new LoginResponse(token, profile));
    }

    @GetMapping("/me")
    public ApiResult<UserProfile> me(HttpServletRequest request) {
        return ApiResult.ok(JwtAuthInterceptor.requireUser(request));
    }
}
