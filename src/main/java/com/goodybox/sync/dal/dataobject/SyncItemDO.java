package com.goodybox.sync.dal.dataobject;

import com.baomidou.mybatisplus.annotation.TableName;

/**
 * 同步条目 DO（sync_items 表）：复合主键 (user_id, uuid)，rev 全账号单调递增。
 * 复合主键不走 MyBatis-Plus Id 体系——增删改查一律走 Wrapper/自定义 SQL。
 */
@TableName("sync_items")
public class SyncItemDO {

    private Long userId;
    private String uuid;
    private String type;
    private String date;
    /** 业务字段 JSON：text/title/desc/done/time/remindMinutes */
    private String data;
    private Integer deleted;
    private Long updatedAt;
    private Long rev;

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getUuid() {
        return uuid;
    }

    public void setUuid(String uuid) {
        this.uuid = uuid;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getDate() {
        return date;
    }

    public void setDate(String date) {
        this.date = date;
    }

    public String getData() {
        return data;
    }

    public void setData(String data) {
        this.data = data;
    }

    public Integer getDeleted() {
        return deleted;
    }

    public void setDeleted(Integer deleted) {
        this.deleted = deleted;
    }

    public Long getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Long updatedAt) {
        this.updatedAt = updatedAt;
    }

    public Long getRev() {
        return rev;
    }

    public void setRev(Long rev) {
        this.rev = rev;
    }
}
