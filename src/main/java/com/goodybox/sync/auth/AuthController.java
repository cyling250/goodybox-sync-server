package com.goodybox.sync.auth;

import com.goodybox.sync.auth.dto.AuthResponse;
import com.goodybox.sync.auth.dto.DeviceDto;
import com.goodybox.sync.auth.dto.LoginRequest;
import com.goodybox.sync.auth.dto.PasswordRequest;
import com.goodybox.sync.auth.dto.RegisterRequest;
import com.goodybox.sync.dal.dataobject.DeviceDO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 账号与设备端点（协议 §2）。鉴权路由的 device 由 AuthInterceptor 注入。
 */
@RestController
@RequestMapping("/api/v1")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("ok", true);
    }

    @PostMapping("/auth/register")
    public AuthResponse register(@Valid @RequestBody RegisterRequest body) {
        return authService.register(body.username, body.password, body.invite, body.deviceName);
    }

    @PostMapping("/auth/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest body) {
        return authService.login(body.username, body.password, body.deviceName);
    }

    @PostMapping("/auth/logout")
    public Map<String, Object> logout(@RequestAttribute("device") DeviceDO device) {
        authService.logout(device);
        return Map.of("ok", true);
    }

    @PostMapping("/auth/password")
    public AuthResponse changePassword(@RequestAttribute("device") DeviceDO device,
                                       @Valid @RequestBody PasswordRequest body) {
        return authService.changePassword(device, body.oldPassword, body.newPassword);
    }

    @GetMapping("/devices")
    public Map<String, Object> listDevices(@RequestAttribute("device") DeviceDO device) {
        authService.touchLastSeen(device.getId());
        List<DeviceDto> devices = authService.listDevices(device.getUserId());
        return Map.of("devices", devices);
    }

    @DeleteMapping("/devices/{id}")
    public Map<String, Object> revokeDevice(@RequestAttribute("device") DeviceDO device,
                                            @PathVariable("id") Long id) {
        authService.revokeDevice(device.getUserId(), id);
        return Map.of("ok", true);
    }
}
