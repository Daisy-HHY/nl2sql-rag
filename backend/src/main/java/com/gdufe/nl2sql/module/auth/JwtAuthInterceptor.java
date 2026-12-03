package com.gdufe.nl2sql.module.auth;

import com.gdufe.nl2sql.common.ApiException;
import com.gdufe.nl2sql.module.auth.AuthModels.UserProfile;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class JwtAuthInterceptor implements HandlerInterceptor {

    public static final String ATTR_USER = "nl2sql.currentUser";

    private final JwtTokenService jwtTokenService;

    public JwtAuthInterceptor(JwtTokenService jwtTokenService) {
        this.jwtTokenService = jwtTokenService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            throw ApiException.unauthorized("请先登录系统");
        }
        String token = authHeader.substring("Bearer ".length()).trim();
        UserProfile user = jwtTokenService.verify(token);
        request.setAttribute(ATTR_USER, user);
        return true;
    }

    public static UserProfile requireUser(HttpServletRequest request) {
        Object attr = request.getAttribute(ATTR_USER);
        if (attr instanceof UserProfile user) {
            return user;
        }
        throw ApiException.unauthorized("未检测到登录态");
    }

    public static UserProfile requireAdmin(HttpServletRequest request) {
        UserProfile user = requireUser(request);
        if (!"ADMIN".equalsIgnoreCase(user.role())) {
            throw ApiException.forbidden("当前操作需要管理员（ADMIN）权限");
        }
        return user;
    }
}
