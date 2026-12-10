package com.goodybox.sync.push;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.goodybox.sync.common.ApiException;
import com.goodybox.sync.dal.dataobject.DeviceDO;
import com.goodybox.sync.dal.dataobject.PushTokenDO;
import com.goodybox.sync.dal.mapper.PushTokenMapper;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 推送兜底域（协议 §4.4）：移动端上报荣耀推送 token。
 * 荣耀 Push REST 通道（服务端下发）依赖开发者凭据，M4 接入——本端点与
 * token 表先行落库。
 */
@RestController
@RequestMapping("/api/v1/push")
public class PushController {

    private final PushTokenMapper pushTokenMapper;

    public PushController(PushTokenMapper pushTokenMapper) {
        this.pushTokenMapper = pushTokenMapper;
    }

    @PostMapping("/register")
    public Map<String, Object> register(@RequestAttribute("device") DeviceDO device,
                                        @RequestBody Map<String, Object> body) {
        Object raw = body == null ? null : body.get("honorToken");
        String token = raw instanceof String s ? s : "";
        if (token.isEmpty() || token.length() > 4096) {
            throw ApiException.badRequest("honorToken 非法");
        }
        PushTokenDO row = new PushTokenDO();
        row.setUserId(device.getUserId());
        row.setDeviceId(device.getId());
        row.setHonorToken(token);
        row.setUpdatedAt(System.currentTimeMillis());
        PushTokenDO existing = pushTokenMapper.selectOne(Wrappers.<PushTokenDO>lambdaQuery()
                .eq(PushTokenDO::getUserId, device.getUserId())
                .eq(PushTokenDO::getDeviceId, device.getId()));
        if (existing == null) {
            try {
                pushTokenMapper.insert(row);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                // 并发同设备重复注册撞 PK (user_id,device_id)：幂等化，冲突即改走 update
                pushTokenMapper.update(row, Wrappers.<PushTokenDO>lambdaUpdate()
                        .eq(PushTokenDO::getUserId, device.getUserId())
                        .eq(PushTokenDO::getDeviceId, device.getId()));
            }
        } else {
            pushTokenMapper.update(row, Wrappers.<PushTokenDO>lambdaUpdate()
                    .eq(PushTokenDO::getUserId, device.getUserId())
                    .eq(PushTokenDO::getDeviceId, device.getId()));
        }
        return Map.of("ok", true);
    }
}
