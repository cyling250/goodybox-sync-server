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
 *
 * <p>devices 行只置 revoked=1 不删除会让表与 token_hash 唯一索引无界增长，故吊销
 * 超过保留期（90 天，与登录日志同口径）的行由 {@link #sweepRevokedDevices} 物理清除，
 * 挂在 SyncService 的定时清扫同拍执行。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    /** 已吊销设备行保留天数（与登录日志同口径 90 天；一期不做配置项） */
    private static final int REVOKED_DEVICE_KEEP_DAYS = 90;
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
        // 吊销即把 last_seen 钉成吊销时刻（devices 表无 revoked_at 列）：吊销后旧 token
        // 查不到在册设备，last_seen 不会再被 touchLastSeen 推进，故 revoked 行的
        // last_seen 恒等于吊销时刻，可直接作为清扫保留期的判据
        revoke.setLastSeen(System.currentTimeMillis());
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

    /**
     * 吊销指定设备；不存在/已吊销/他人设备 → 404（不泄露存在性）。
     *
     * <p>同时把 last_seen 写成吊销时刻，作为 {@link #sweepRevokedDevices} 的保留期起点
     * （devices 表无 revoked_at 列；吊销后该 token 已失效，last_seen 不再增长）。
     */
    @Transactional
    public void revokeDevice(Long userId, Long deviceId) {
        int updated = deviceMapper.update(null, Wrappers.<DeviceDO>lambdaUpdate()
                .set(DeviceDO::getRevoked, 1)
                .set(DeviceDO::getLastSeen, System.currentTimeMillis())
                .eq(DeviceDO::getId, deviceId)
                .eq(DeviceDO::getUserId, userId)
                .eq(DeviceDO::getRevoked, 0));
        if (updated == 0) {
            throw ApiException.notFound("设备不存在");
        }
    }

    /**
     * 物理清除吊销超过保留期的设备行（与登录日志同拍、同 90 天口径；旁路：失败仅告警）。
     *
     * <p>保留期起点用 last_seen：吊销时该列被写成吊销时刻（见 {@link #revokeDevice} 与
     * {@link #changePassword} 的批量吊销），吊销后 token 失效、不再有 last_seen 推进，
     * 故 revoked=1 的行满足 "last_seen = 吊销时刻"。本改动前就存在的历史吊销行没有
     * 这个写入，last_seen 是最后一次活跃时刻（≤ 吊销时刻），即只会被更早清掉；它们
     * 的 token 早已失效，删除不影响在册设备，也不影响对端（对端靠 401 重新登录）。
     * 不删未吊销行：活跃设备无论多老都保留。
     */
    public void sweepRevokedDevices() {
        try {
            long cutoff = System.currentTimeMillis() - REVOKED_DEVICE_KEEP_DAYS * 24L * 60L * 60L * 1000L;
            int removed = deviceMapper.delete(Wrappers.<DeviceDO>lambdaQuery()
                    .eq(DeviceDO::getRevoked, 1)
                    .lt(DeviceDO::getLastSeen, cutoff));
            if (removed > 0) {
                log.info("revoked_device_swept removed={}", removed);
            }
        } catch (Exception e) {
            // 维护旁路：清扫失败不影响同步与登录主流程
            log.warn("已吊销设备清扫失败（旁路忽略）", e);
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
