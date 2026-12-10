package com.goodybox.sync.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.goodybox.sync.auth.dto.AuthResponse;
import com.goodybox.sync.auth.dto.DeviceDto;
import com.goodybox.sync.common.ApiException;
import com.goodybox.sync.common.ErrorMessages;
import com.goodybox.sync.config.AppProperties;
import com.goodybox.sync.dal.dataobject.DeviceDO;
import com.goodybox.sync.dal.dataobject.UserDO;
import com.goodybox.sync.dal.mapper.DeviceMapper;
import com.goodybox.sync.dal.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

/**
 * 账号域 BO（协议 §2 语义）：
 * 注册（邀请码门槛，空=关闭注册 403）/登录（401 不区分用户名密码，防枚举）/
 * 登出（删当前设备记录）/改密（吊销其他会话 + 当前设备换发新 token）/
 * 设备列表与吊销（重复吊销/他人设备/不存在 → 404）。
 * 注册/登录/登出/改密埋点写登录日志（LoginLogService，审计旁路不改变既有流程）。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final java.util.regex.Pattern USERNAME =
            java.util.regex.Pattern.compile("^[A-Za-z0-9_.\\-]{2,32}$");

    private final UserMapper userMapper;
    private final DeviceMapper deviceMapper;
    private final AppProperties properties;
    private final LoginLogService loginLogService;

    public AuthService(UserMapper userMapper, DeviceMapper deviceMapper, AppProperties properties,
                       LoginLogService loginLogService) {
        this.userMapper = userMapper;
        this.deviceMapper = deviceMapper;
        this.properties = properties;
        this.loginLogService = loginLogService;
    }

    /** 审计埋点取当前请求 IP（remoteAddr；非 Web 上下文如定时调度返回空串） */
    private static String currentIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest().getRemoteAddr();
        }
        return "";
    }

    /** token → 在册设备（哈希前像查询；吊销/登出后查无即 401） */
    public DeviceDO findDeviceByToken(String token) {
        return deviceMapper.selectOne(Wrappers.<DeviceDO>lambdaQuery()
                .eq(DeviceDO::getTokenHash, Credentials.tokenHash(token))
                .eq(DeviceDO::getRevoked, 0));
    }

    public void touchLastSeen(Long deviceId) {
        DeviceDO d = new DeviceDO();
        d.setId(deviceId);
        d.setLastSeen(System.currentTimeMillis());
        deviceMapper.updateById(d);
    }

    @Transactional
    public AuthResponse register(String username, String password, String invite, String deviceName) {
        if (username == null || !USERNAME.matcher(username.trim()).matches()) {
            loginLogService.record(username, currentIp(), LoginLogResult.BAD_REQUEST);
            throw ApiException.badRequest("用户名不合法（2-32 位字母数字_.-）");
        }
        String name = username.trim();
        if (password == null || password.length() < 6) {
            loginLogService.record(name, currentIp(), LoginLogResult.BAD_REQUEST);
            throw ApiException.badRequest("密码至少 6 位");
        }
        List<String> invites = properties.inviteList();
        if (invites.isEmpty()) {
            loginLogService.record(name, currentIp(), LoginLogResult.REG_CLOSED);
            throw ApiException.forbidden(ErrorMessages.REG_CLOSED);
        }
        if (!invites.contains(invite == null ? "" : invite.trim())) {
            loginLogService.record(name, currentIp(), LoginLogResult.INVITE_WRONG);
            throw ApiException.forbidden(ErrorMessages.INVITE_WRONG);
        }
        if (userMapper.selectCount(Wrappers.<UserDO>lambdaQuery()
                .eq(UserDO::getUsername, name)) > 0) {
            loginLogService.record(name, currentIp(), LoginLogResult.BAD_REQUEST);
            throw ApiException.badRequest("用户名已存在");
        }
        long now = System.currentTimeMillis();
        UserDO user = new UserDO();
        user.setUsername(name);
        user.setPassHash(Credentials.hashPassword(password));
        user.setCreatedAt(now);
        try {
            userMapper.insert(user);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 并发同名注册撞 uk_users_username（上方预检查只拦常规窗口）：落友好 400
            loginLogService.record(name, currentIp(), LoginLogResult.BAD_REQUEST);
            throw ApiException.badRequest("用户名已存在");
        }
        AuthResponse issued = issueDevice(user.getId(), deviceName);
        loginLogService.record(name, currentIp(), LoginLogResult.SUCCESS);
        log.info("user_registered userId={} username={}", user.getId(), name);
        return issued;
    }

    public AuthResponse login(String username, String password, String deviceName) {
        // 登录失败统一 401（不区分无此用户/密码错，防枚举）
        String name = username == null ? "" : username.trim();
        UserDO user = userMapper.selectOne(Wrappers.<UserDO>lambdaQuery()
                .eq(UserDO::getUsername, name));
        if (user == null || !Credentials.verifyPassword(password, user.getPassHash())) {
            // 日志如实记 username，响应仍统一 401，防枚举口径不变
            loginLogService.record(name, currentIp(), LoginLogResult.WRONG_PASSWORD);
            throw ApiException.unauthorized("用户名或密码错误");
        }
        AuthResponse issued = issueDevice(user.getId(), deviceName);
        loginLogService.record(name, currentIp(), LoginLogResult.SUCCESS);
        return issued;
    }

    /** 登出 = 删除当前设备记录（token 随哈希消失即时失效） */
    @Transactional
    public void logout(DeviceDO device) {
        deviceMapper.delete(Wrappers.<DeviceDO>lambdaQuery()
                .eq(DeviceDO::getId, device.getId())
                .eq(DeviceDO::getUserId, device.getUserId()));
        // DeviceDO 无 username：经 userId 点查补全（查不到记空串）
        UserDO user = userMapper.selectById(device.getUserId());
        loginLogService.record(user == null ? "" : user.getUsername(),
                currentIp(), LoginLogResult.LOGOUT);
    }

    /** 改密：吊销其他会话；当前设备换发新 token（旧 token 即刻失效） */
    @Transactional
    public AuthResponse changePassword(DeviceDO device, String oldPassword, String newPassword) {
        if (newPassword == null || newPassword.length() < 6) {
            throw ApiException.badRequest("新密码至少 6 位");
        }
        UserDO user = userMapper.selectById(device.getUserId());
        if (user == null || !Credentials.verifyPassword(oldPassword, user.getPassHash())) {
            loginLogService.record(user == null ? "" : user.getUsername(),
                    currentIp(), LoginLogResult.OLD_PASSWORD_WRONG);
            throw ApiException.forbidden("旧密码错误");
        }
        UserDO upd = new UserDO();
        upd.setId(user.getId());
        upd.setPassHash(Credentials.hashPassword(newPassword));
        userMapper.updateById(upd);
        DeviceDO revoke = new DeviceDO();
        revoke.setRevoked(1);
        deviceMapper.update(revoke, Wrappers.<DeviceDO>lambdaUpdate()
                .eq(DeviceDO::getUserId, device.getUserId())
                .ne(DeviceDO::getId, device.getId()));
        AuthResponse issued = issueDevice(user.getId(), device.getName());
        deviceMapper.deleteById(device.getId());
        loginLogService.record(user.getUsername(), currentIp(), LoginLogResult.SUCCESS);
        return issued;
    }

    public List<DeviceDto> listDevices(Long userId) {
        return deviceMapper.selectList(Wrappers.<DeviceDO>lambdaQuery()
                        .eq(DeviceDO::getUserId, userId)
                        .eq(DeviceDO::getRevoked, 0)
                        .orderByAsc(DeviceDO::getId))
                .stream()
                .map(d -> new DeviceDto(d.getId(), d.getName(), d.getLastSeen()))
                .toList();
    }

    /** 吊销指定设备；不存在/已吊销/他人设备 → 404（不泄露存在性） */
    @Transactional
    public void revokeDevice(Long userId, Long deviceId) {
        int updated = deviceMapper.update(null, Wrappers.<DeviceDO>lambdaUpdate()
                .set(DeviceDO::getRevoked, 1)
                .eq(DeviceDO::getId, deviceId)
                .eq(DeviceDO::getUserId, userId)
                .eq(DeviceDO::getRevoked, 0));
        if (updated == 0) {
            throw ApiException.notFound("设备不存在");
        }
    }

    private AuthResponse issueDevice(Long userId, String deviceName) {
        String token = Credentials.newToken();
        long now = System.currentTimeMillis();
        String name = deviceName == null ? "" : deviceName.trim();
        if (name.length() > 64) {
            name = name.substring(0, 64);
        }
        if (name.isEmpty()) {
            name = "未命名设备";
        }
        DeviceDO d = new DeviceDO();
        d.setUserId(userId);
        d.setName(name);
        d.setTokenHash(Credentials.tokenHash(token));
        d.setCreatedAt(now);
        d.setLastSeen(now);
        d.setRevoked(0);
        deviceMapper.insert(d);
        return new AuthResponse(token, d.getId());
    }
}
