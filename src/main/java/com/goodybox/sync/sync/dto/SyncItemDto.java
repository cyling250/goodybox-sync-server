package com.goodybox.sync.sync.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 同步条目 DTO（协议 §3 wire 形态）。rev 仅 pull 返回（推送端忽略）。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public class SyncItemDto {

    public String uuid;
    public String type;
    public String date;
    public String title = "";
    public String desc = "";
    public String text = "";
    public boolean done;
    public String time = "";
    public int remindMinutes = -1;
    /** 端到端加密信封（E2EE v1: "gb1:<base64>"；非空时服务端盲存密文，不解析明文内容） */
    public String cipher = "";
    public boolean deleted;
    /** 包装类型：缺失（null）与负值都在校验面拒绝（协议 §3 必填） */
    public Long updated_at;
    public Long rev;
}
