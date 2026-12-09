// ============================================================
// HTTP 骨架（node:http / node:https 直出，零框架——需求书 §5.1）：
//   * 路由注册表（method+path 精确匹配 + 一条动态 DELETE /devices/{id}）；
//   * JSON 读写收口：请求体 1MB 上限（超限 413）、解析失败 400；
//   * 鉴权：Authorization: Bearer <token> → 查 devices 表（token 哈希前像），
//     auth 路由未带/带坏 token 一律 401；
//   * /auth/* 按 IP 限速（10 次/分钟，判定纯函数在 auth.ts）；
//   * 处理器异常统一 500 收口（headersSent 已写头则只断连，防协议错乱）；
//   * 请求日志只记方法/路径/状态/耗时——body 与 token 永不入日志。
// ============================================================

import http from "node:http";
import https from "node:https";
import { readFileSync } from "node:fs";
import type { IncomingMessage, Server, ServerResponse } from "node:http";
import type { DatabaseSync } from "node:sqlite";
import { log } from "./log.ts";
import { findDeviceByToken, authRateAllowed } from "./auth.ts";
import type { DeviceRow } from "./db.ts";
import type { Config } from "./config.ts";

/** 处理器上下文：body 已解析（仅带体方法有），device 已通过鉴权（auth 路由） */
export interface Ctx {
  db: DatabaseSync;
  config: Config;
  req: IncomingMessage;
  url: URL;
  body: unknown;
  /** 鉴权通过后注入（auth=false 的路由恒 null） */
  device: DeviceRow | null;
  /** 客户端 IP（限速/日志用） */
  ip: string;
}

export type Handler = (ctx: Ctx) => unknown | Promise<unknown>;

export interface Route {
  method: string;
  /** 精确路径；动态段见 pattern */
  path?: string;
  /** 动态路由：正则（仅设备吊销 DELETE /devices/{id} 一条，协议 §2） */
  pattern?: RegExp;
  handler: Handler;
  /** 需要鉴权（默认 false） */
  auth?: boolean;
  /** /auth/* 限速（默认 false） */
  rateLimit?: boolean;
}

const kBodyLimitBytes = 1024 * 1024;

export function sendJson(res: ServerResponse, status: number, obj: unknown): void {
  const raw = JSON.stringify(obj);
  res.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "content-length": Buffer.byteLength(raw),
  });
  res.end(raw);
}

/** 读体：超限不炸连接——继续把流读完（内容丢弃），由调用方按 overflow 回 413。
 *  中途 destroy 会让客户端 ECONNRESET 读不到响应，HTTP 语义脏。 */
function readBody(
  req: IncomingMessage,
  limitBytes: number,
): Promise<{ raw: string; overflow: boolean }> {
  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = [];
    let size = 0;
    let overflow = false;
    req.on("data", (c: Buffer) => {
      size += c.length;
      if (size > limitBytes) {
        overflow = true;
        chunks.length = 0; // 超限内容一律丢弃，内存有界
        return;
      }
      if (!overflow) chunks.push(c);
    });
    req.on("end", () => resolve({ raw: Buffer.concat(chunks).toString("utf8"), overflow }));
    req.on("error", reject);
  });
}

function clientIp(req: IncomingMessage): string {
  return req.socket.remoteAddress ?? "unknown";
}

export interface AppOptions {
  config: Config;
  db: DatabaseSync;
  routes: Route[];
}

export function createAppServer(opts: AppOptions): Server {
  const { config, db, routes } = opts;

  const requestHandler = async (req: IncomingMessage, res: ServerResponse) => {
    const started = Date.now();
    const url = new URL(req.url ?? "/", "http://local");
    try {
      const route = matchRoute(routes, req.method ?? "GET", url.pathname);
      if (!route) {
        sendJson(res, 404, { error: "未知端点" });
        return;
      }
      // 限速（/auth/*）：先于 body 读取，超限快速失败
      if (route.rateLimit && !authRateAllowed(clientIp(req), Date.now())) {
        sendJson(res, 429, { error: "请求过于频繁，稍后再试" });
        return;
      }
      // 鉴权（Bearer token → sha256 → devices.token_hash 前像查询）
      let device: DeviceRow | null = null;
      if (route.auth) {
        const bearer = /^Bearer\s+(.+)$/i.exec(req.headers.authorization ?? "");
        const token = bearer?.[1]?.trim() ?? "";
        device = token ? findDeviceByToken(db, token) : null;
        if (!device) {
          sendJson(res, 401, { error: "未认证或 token 失效" });
          return;
        }
      }
      // body 读取与解析（带体方法；空体 = null）
      let body: unknown = null;
      if (req.method === "POST" || req.method === "PUT" || req.method === "PATCH") {
        const { raw, overflow } = await readBody(req, kBodyLimitBytes);
        if (overflow) {
          sendJson(res, 413, { error: "请求体超限（上限 1MB）" });
          return;
        }
        if (raw.length > 0) {
          try {
            body = JSON.parse(raw);
          } catch {
            sendJson(res, 400, { error: "请求体不是合法 JSON" });
            return;
          }
        }
      }
      const result = await route.handler({
        db,
        config,
        req,
        url,
        body,
        device,
        ip: clientIp(req),
      });
      sendJson(res, 200, result ?? { ok: true });
    } catch (err) {
      // 业务错误：处理器抛 code(4xx)+expose(用户文案) → 按码直发（协议 §1 错误契约）
      const e = err as { code?: unknown; expose?: unknown };
      if (typeof e.code === "number" && typeof e.expose === "string"
          && e.code >= 400 && e.code < 500) {
        sendJson(res, e.code, { error: e.expose });
        return;
      }
      log("handler_error", {
        method: req.method,
        path: url.pathname,
        message: err instanceof Error ? err.message : String(err),
      });
      if (res.headersSent) {
        res.destroy(); // 已写头不能二次 writeHead，只断连防挂死
        return;
      }
      sendJson(res, 500, { error: "内部错误" });
    } finally {
      log("http", {
        method: req.method,
        path: url.pathname,
        status: res.statusCode,
        ms: Date.now() - started,
      });
    }
  };

  if (config.tlsCert && config.tlsKey) {
    return https.createServer(
      { cert: readFileSync(config.tlsCert), key: readFileSync(config.tlsKey) },
      (req, res) => void requestHandler(req, res),
    );
  }
  return http.createServer((req, res) => void requestHandler(req, res));
}

function matchRoute(routes: Route[], method: string, pathname: string): Route | null {
  for (const r of routes) {
    if (r.method !== method) continue;
    if (r.path && r.path === pathname) return r;
    if (r.pattern && r.pattern.test(pathname)) return r;
  }
  return null;
}
