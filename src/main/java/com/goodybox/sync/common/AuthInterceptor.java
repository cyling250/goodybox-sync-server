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

    private final AuthService authService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AuthInterceptor(AuthService authService) {
        this.authService = authService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) throws Exception {
        String header = request.getHeader("Authorization");
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("^Bearer\\s+(.+)$", java.util.regex.Pattern.CASE_INSENSITIVE)
                        .matcher(header == null ? "" : header);
        String token = m.find() ? m.group(1).trim() : "";
        DeviceDO device = token.isEmpty() ? null : authService.findDeviceByToken(token);
        if (device == null) {
            response.setStatus(401);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                    objectMapper.writeValueAsString(java.util.Map.of("error", "未认证或 token 失效")));
            return false;
        }
        request.setAttribute("device", device);
        return true;
    }
}
