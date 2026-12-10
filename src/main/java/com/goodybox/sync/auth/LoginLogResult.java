package com.goodybox.sync.auth;

/**
 * 登录日志 result 枚举常量（设计 §3.1：成功失败都记）。仅服务端审计取证用，不进协议。
 */
public final class LoginLogResult {

    private LoginLogResult() {
    }

    /** 注册 / 登录 / 改密成功 */
    public static final String SUCCESS = "SUCCESS";

    /** 登录失败统一 401 分支（不区分账号不存在——防枚举口径不变，日志如实记 username） */
    public static final String WRONG_PASSWORD = "WRONG_PASSWORD";

    /** 注册时邀请码白名单为空（403"注册已关闭"） */
    public static final String REG_CLOSED = "REG_CLOSED";

    /** 注册邀请码不在白名单（403"邀请码错误"） */
    public static final String INVITE_WRONG = "INVITE_WRONG";

    /** 改密旧密码错误（403"旧密码错误"） */
    public static final String OLD_PASSWORD_WRONG = "OLD_PASSWORD_WRONG";

    /** 注册参数非法 / 用户名已存在（400 族拒绝） */
    public static final String BAD_REQUEST = "BAD_REQUEST";

    /** /auth/* 限速 429（RateLimitFilter 记录，不读 body，username 恒空串） */
    public static final String RATE_LIMITED = "RATE_LIMITED";

    /** 登出成功（DeviceDO 无 username，经 userId 点查 user 表补全） */
    public static final String LOGOUT = "LOGOUT";
}
