// ============================================================
// 账号域（协议 §2）：注册（邀请码门槛）/登录/登出/改密/设备管理。
//
// 凭据纪律（需求书 §5.3/§5.6）：
//   * 密码 node:crypto 内置 scrypt（随机盐 16B，派生 64B）；
//   * token = randomBytes(32) hex，只存 sha256 哈希（devices.token_hash）；
//   * 哈希比较 timingSafeEqual；
//   * /auth/* 按 IP 限速 10 次/分钟（判定纯函数可单测）；
//   * 改密吊销除当前设备外的全部会话；登出=删除当前设备记录
//    （桌面/移动端随之清本地 token 重登）。
// ============================================================

import { createHash, randomBytes, scryptSync, timingSafeEqual } from "node:crypto";
import type { DatabaseSync } from "node:sqlite";
import type { Route, Ctx } from "./httpd.ts";
import type { DeviceRow } from "./db.ts";
import { log } from "./log.ts";

// ---- 密码与 token 原语 ----

const kScryptKeyLen = 64;

export function hashPassword(password: string): string {
  const salt = randomBytes(16);
  const key = scryptSync(password, salt, kScryptKeyLen);
  return `s1$${salt.toString("hex")}$${key.toString("hex")}`;
}

export function verifyPassword(password: string, stored: string): boolean {
  const parts = stored.split("$");
  if (parts.length !== 3 || parts[0] !== "s1") return false;
  const salt = Buffer.from(parts[1], "hex");
  const expect = Buffer.from(parts[2], "hex");
  if (salt.length !== 16 || expect.length !== kScryptKeyLen) return false;
  const actual = scryptSync(password, salt, kScryptKeyLen);
  return timingSafeEqual(actual, expect);
}

export function tokenHashOf(token: string): string {
  return createHash("sha256").update(token, "utf8").digest("hex");
}

function newToken(): string {
  return randomBytes(32).toString("hex");
}

/** token → 设备行（哈希前像索引查询；吊销/登出后查无即 401 路径） */
export function findDeviceByToken(db: DatabaseSync, token: string): DeviceRow | null {
  const row = db
    .prepare(
      "SELECT * FROM devices WHERE token_hash = ? AND revoked = 0",
    )
    .get(tokenHashOf(token)) as DeviceRow | undefined;
  return row ?? null;
}

// ---- /auth/* 限速（纯函数判定，状态由模块级 Map 持有）----

const kRateLimit = 10;
const kRateWindowMs = 60_000;
const rateWindows = new Map<string, { start: number; count: number }>();

/** 判定 + 记账一体：allow 计一次；deny 不计（超限持续期间的重复请求不续期） */
export function authRateAllowed(ip: string, nowMs: number): boolean {
  const w = rateWindows.get(ip);
  if (!w || nowMs - w.start >= kRateWindowMs) {
    rateWindows.set(ip, { start: nowMs, count: 1 });
    return true;
  }
  if (w.count >= kRateLimit) return false;
  w.count += 1;
  return true;
}

/** 测试辅助：清空限速窗口 */
export function resetRateLimit(): void {
  rateWindows.clear();
}

// ---- 校验 ----

const kUsernameRe = /^[A-Za-z0-9_.\-]{2,32}$/;

function asObj(v: unknown): Record<string, unknown> | null {
  return v && typeof v === "object" && !Array.isArray(v)
    ? (v as Record<string, unknown>)
    : null;
}

function str(v: unknown): string {
  return typeof v === "string" ? v : "";
}

function trimName(name: string): string {
  const t = name.trim().slice(0, 64);
  return t.length > 0 ? t : "未命名设备";
}

// ---- 设备签发 ----

function issueDevice(db: DatabaseSync, userId: number, deviceName: string): {
  token: string;
  deviceId: number;
} {
  const token = newToken();
  const now = Date.now();
  const r = db
    .prepare(
      "INSERT INTO devices (user_id, name, token_hash, created_at, last_seen, revoked) VALUES (?, ?, ?, ?, ?, 0)",
    )
    .run(userId, deviceName, tokenHashOf(token), now, now);
  return { token, deviceId: Number(r.lastInsertRowid) };
}

function touchLastSeen(db: DatabaseSync, deviceId: number): void {
  db.prepare("UPDATE devices SET last_seen = ? WHERE id = ?").run(Date.now(), deviceId);
}

// ---- 路由 ----

export const authRoutes: Route[] = [
  {
    method: "GET",
    path: "/api/v1/health",
    handler: () => ({ ok: true }),
  },
  {
    method: "POST",
    path: "/api/v1/auth/register",
    rateLimit: true,
    handler: (ctx: Ctx) => registerHandler(ctx),
  },
  {
    method: "POST",
    path: "/api/v1/auth/login",
    rateLimit: true,
    handler: (ctx: Ctx) => loginHandler(ctx),
  },
  {
    method: "POST",
    path: "/api/v1/auth/logout",
    auth: true,
    handler: (ctx: Ctx) => {
      // 登出 = 删除当前设备记录（token 随哈希消失即时失效；桌面/移动端清本地凭据）
      ctx.db.prepare("DELETE FROM devices WHERE id = ? AND user_id = ?").run(
        ctx.device!.id,
        ctx.device!.user_id,
      );
      return { ok: true };
    },
  },
  {
    method: "POST",
    path: "/api/v1/auth/password",
    auth: true,
    handler: (ctx: Ctx) => passwordHandler(ctx),
  },
  {
    method: "GET",
    path: "/api/v1/devices",
    auth: true,
    handler: (ctx: Ctx) => {
      touchLastSeen(ctx.db, ctx.device!.id);
      const rows = ctx.db
        .prepare(
          "SELECT id, name, last_seen AS lastSeen FROM devices WHERE user_id = ? AND revoked = 0 ORDER BY id",
        )
        .all(ctx.device!.user_id);
      return { devices: rows };
    },
  },
  {
    method: "DELETE",
    pattern: /^\/api\/v1\/devices\/(\d+)$/,
    auth: true,
    handler: (ctx: Ctx) => {
      const id = Number(/^\/api\/v1\/devices\/(\d+)$/.exec(ctx.url.pathname)![1]);
      const r = ctx.db
        .prepare("UPDATE devices SET revoked = 1 WHERE id = ? AND user_id = ? AND revoked = 0")
        .run(id, ctx.device!.user_id);
      if (r.changes === 0)
        throw Object.assign(new Error("no such device"), { code: 404, expose: "设备不存在" });
      return { ok: true };
    },
  },
];

function registerHandler(ctx: Ctx): { token: string; deviceId: number } {
  const body = asObj(ctx.body);
  const username = str(body?.username).trim();
  const password = str(body?.password);
  const invite = str(body?.invite).trim();
  if (!kUsernameRe.test(username))
    throw http400("用户名不合法（2-32 位字母数字_.-）");
  if (password.length < 6) throw http400("密码至少 6 位");
  // 邀请码门槛：配置为空 = 注册关闭；不在白名单 = 403（协议 §1）
  if (ctx.config.invites.length === 0) throw http403("注册已关闭");
  if (!ctx.config.invites.includes(invite)) throw http403("邀请码错误");
  const dup = ctx.db.prepare("SELECT id FROM users WHERE username = ?").get(username);
  if (dup) throw http400("用户名已存在");
  const now = Date.now();
  const r = ctx.db
    .prepare("INSERT INTO users (username, pass_hash, created_at) VALUES (?, ?, ?)")
    .run(username, hashPassword(password), now);
  const userId = Number(r.lastInsertRowid);
  const issued = issueDevice(ctx.db, userId, trimName(str(body?.deviceName)));
  log("user_registered", { userId, username });
  return issued;
}

function loginHandler(ctx: Ctx): { token: string; deviceId: number } {
  const body = asObj(ctx.body);
  const username = str(body?.username).trim();
  const password = str(body?.password);
  const user = ctx.db
    .prepare("SELECT * FROM users WHERE username = ?")
    .get(username) as { id: number; pass_hash: string } | undefined;
  if (!user || !verifyPassword(password, user.pass_hash))
    throw http401WithStatus(); // 登录失败统一 401（不区分无此用户/密码错，防枚举）
  const issued = issueDevice(ctx.db, user.id, trimName(str(body?.deviceName)));
  return issued;
}

function passwordHandler(ctx: Ctx): { token: string; deviceId: number } {
  const body = asObj(ctx.body);
  const oldPassword = str(body?.oldPassword);
  const newPassword = str(body?.newPassword);
  if (newPassword.length < 6) throw http400("新密码至少 6 位");
  const user = ctx.db
    .prepare("SELECT * FROM users WHERE id = ?")
    .get(ctx.device!.user_id) as { id: number; pass_hash: string } | undefined;
  if (!user || !verifyPassword(oldPassword, user.pass_hash)) {
    // 带体方法已过鉴权，旧密码错 = 403（身份在但操作未授权）
    throw Object.assign(new Error("旧密码错误"), { code: 403, expose: "旧密码错误" });
  }
  ctx.db
    .prepare("UPDATE users SET pass_hash = ? WHERE id = ?")
    .run(hashPassword(newPassword), user.id);
  // 吊销其他会话：除当前设备外全部 revoked（协议 §2「改密并吊销其他会话」）
  ctx.db
    .prepare("UPDATE devices SET revoked = 1 WHERE user_id = ? AND id != ?")
    .run(user.id, ctx.device!.id);
  // 当前设备轮换 token（新 token 在响应里，旧 token 即刻失效）
  const issued = issueDevice(ctx.db, user.id, ctx.device!.name);
  ctx.db.prepare("DELETE FROM devices WHERE id = ?").run(ctx.device!.id);
  return issued;
}

// ---- HTTP 错误辅助（code 直接作为响应状态码，httpd 统一收口）----

function http400(message: string): Error {
  return Object.assign(new Error(message), { code: 400, expose: message });
}

function http403(message: string): Error {
  return Object.assign(new Error(message), { code: 403, expose: message });
}

function http401WithStatus(): never {
  throw Object.assign(new Error("unauthorized"), { code: 401, expose: "用户名或密码错误" });
}

export { http400, http403 };
