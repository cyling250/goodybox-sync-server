package com.goodybox.sync.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("relay_jobs")
public class RelayJobDO {

    @TableId(type = IdType.INPUT)
    private String id;
    private Long userId;
    private Long sourceDeviceId;
    private Long workerDeviceId;
    private String status;
    private Integer encrypted;
    private String commandPayload;
    private String resultPayload;
    private String errorMsg;
    private Long createdAt;
    private Long updatedAt;
    private Long expiresAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getSourceDeviceId() { return sourceDeviceId; }
    public void setSourceDeviceId(Long sourceDeviceId) { this.sourceDeviceId = sourceDeviceId; }
    public Long getWorkerDeviceId() { return workerDeviceId; }
    public void setWorkerDeviceId(Long workerDeviceId) { this.workerDeviceId = workerDeviceId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getEncrypted() { return encrypted; }
    public void setEncrypted(Integer encrypted) { this.encrypted = encrypted; }
    public String getCommandPayload() { return commandPayload; }
    public void setCommandPayload(String commandPayload) { this.commandPayload = commandPayload; }
    public String getResultPayload() { return resultPayload; }
    public void setResultPayload(String resultPayload) { this.resultPayload = resultPayload; }
    public String getErrorMsg() { return errorMsg; }
    public void setErrorMsg(String errorMsg) { this.errorMsg = errorMsg; }
    public Long getCreatedAt() { return createdAt; }
    public void setCreatedAt(Long createdAt) { this.createdAt = createdAt; }
    public Long getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Long updatedAt) { this.updatedAt = updatedAt; }
    public Long getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Long expiresAt) { this.expiresAt = expiresAt; }
}
