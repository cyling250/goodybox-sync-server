package com.goodybox.sync.dal.dataobject;

import com.baomidou.mybatisplus.annotation.TableName;

/**
 * 荣耀推送 token DO（push_tokens 表，M4 消费）。
 */
@TableName("push_tokens")
public class PushTokenDO {

    private Long userId;
    private Long deviceId;
    private String honorToken;
    private Long updatedAt;

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public Long getDeviceId() {
        return deviceId;
    }

    public void setDeviceId(Long deviceId) {
        this.deviceId = deviceId;
    }

    public String getHonorToken() {
        return honorToken;
    }

    public void setHonorToken(String honorToken) {
        this.honorToken = honorToken;
    }

    public Long getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Long updatedAt) {
        this.updatedAt = updatedAt;
    }
}
