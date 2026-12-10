package com.goodybox.sync.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.goodybox.sync.auth.AuthService;
import com.goodybox.sync.dal.dataobject.DeviceDO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Bearer 鉴权拦截（协议 §1/§2）：/api/v1/** 中除注册/登录/健康检查外一律
 * 需要 token；通过后把 DeviceDO 挂 request attribute 供控制器取用。
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    // Bearer 头解析（大小写不敏感），静态编译一次复用
    private static final java.util.regex.Pattern BEARER =
            java.util.regex.Pattern.compile("^Bearer\\s+(.+)$", java.util.regex.Pattern.CASE_INSENSITIVE);

    private final AuthService authService;
    private final ObjectMapper objectMapper;

    public AuthInterceptor(AuthService authService, ObjectMapper objectMapper) {
        this.authService = authService;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) throws Exception {
        String header = request.getHeader("Authorization");
        java.util.regex.Matcher m = BEARER.matcher(header == null ? "" : header);
        String token = m.find() ? m.group(1).trim() : "";
        DeviceDO device = token.isEmpty() ? null : authService.findDeviceByToken(token);
        if (device == null) {
            // 401 不区分缺失/伪造/吊销（协议 §1：客户端收到即视为登录失效），文案走常量
            response.setStatus(401);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                    objectMapper.writeValueAsString(java.util.Map.of("error", ErrorMessages.AUTH_EXPIRED)));
            return false;
        }
        request.setAttribute("device", device);
        return true;
    }
}
