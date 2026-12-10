package com.goodybox.sync.common;

/**
 * 协议 §1 错误契约文案常量（设计批 A1 收敛：原散落在各过滤器/拦截器/BO 的字面量）。
 * 客户端弹窗匹配依赖文案稳定，改动需同步 docs/protocol.md 错误契约。
 */
public final class ErrorMessages {

    private ErrorMessages() {
    }

    /** 401：token 校验失败统一文案（客户端收到 401 即视为登录失效） */
    public static final String AUTH_EXPIRED = "登录已失效，请重新登录";

    /** 403：邀请码门槛两种拒绝（注册关闭优先于邀请码校验） */
    public static final String REG_CLOSED = "注册已关闭";
    public static final String INVITE_WRONG = "邀请码错误";

    /** 413：写体超上限（1MB） */
    public static final String BODY_TOO_LARGE = "请求体超限（上限 1MB）";

    /** 429：/auth/* 限速 */
    public static final String RATE_LIMITED = "请求过于频繁，稍后再试";

    /** 500：未知异常统一兜底 */
    public static final String INTERNAL = "内部错误";
}
