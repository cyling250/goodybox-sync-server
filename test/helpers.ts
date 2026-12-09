// ============================================================
// 测试基建：临时数据目录 + 随机端口起服 + fetch 客户端。
// 每个用例独立实例（隔离 SQLite/限速状态），vitest 并发文件级互不影响。
// ============================================================

import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { AddressInfo } from "node:net";
import type { DatabaseSync } from "node:sqlite";
import { openDatabase } from "../src/db.ts";
import { createAppServer, type Route } from "../src/httpd.ts";
import { authRoutes, resetRateLimit } from "../src/auth.ts";
import { syncRoutes } from "../src/sync.ts";
import { pushRoutes } from "../src/push.ts";
import { loadConfig, type Config } from "../src/config.ts";

export interface TestServer {
  base: string;
  config: Config;
  /** 直接暴露（域函数单测用：sweepTombstones 等） */
  db: DatabaseSync;
  close: () => Promise<void>;
}

/** 起一个测试实例：http、随机端口、临时数据目录、邀请码默认 TEST-INVITE */
export async function startTestServer(
  opts?: { invites?: string[] },
): Promise<TestServer> {
  resetRateLimit(); // 限速是模块级状态，必须每实例清零
  const dir = mkdtempSync(join(tmpdir(), "goodybox-sync-test-"));
  const config: Config = {
    ...loadConfig({} as NodeJS.ProcessEnv),
    dataDir: dir,
    invites: opts?.invites ?? ["TEST-INVITE"],
  };
  const db = openDatabase(join(dir, "test.db"));
  const routes: Route[] = [...authRoutes, ...syncRoutes, ...pushRoutes];
  const server = createAppServer({ config, db, routes });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const port = (server.address() as AddressInfo).port;
  return {
    base: `http://127.0.0.1:${port}`,
    config,
    db,
    close: () =>
      new Promise<void>((resolve) => {
        server.close(() => {
          db.close();
          resolve();
        });
      }),
  };
}

export async function withTestServer<T>(
  fn: (s: TestServer) => Promise<T>,
  opts?: { invites?: string[] },
): Promise<T> {
  const s = await startTestServer(opts);
  try {
    return await fn(s);
  } finally {
    await s.close();
  }
}

export interface ApiResult {
  status: number;
  json: any;
}

export async function api(
  base: string,
  method: string,
  path: string,
  opts?: { token?: string; body?: unknown },
): Promise<ApiResult> {
  const headers: Record<string, string> = {};
  if (opts?.token) headers.authorization = `Bearer ${opts.token}`;
  let bodyStr: string | undefined;
  if (opts?.body !== undefined) {
    headers["content-type"] = "application/json";
    bodyStr = JSON.stringify(opts.body);
  }
  const res = await fetch(base + path, { method, headers, body: bodyStr });
  const text = await res.text();
  return { status: res.status, json: text.length > 0 ? JSON.parse(text) : null };
}

export interface Authed {
  token: string;
  deviceId: number;
}

/** 注册即登录（邀请码默认同 helpers 口径） */
export async function registerUser(
  base: string,
  username: string,
  deviceName = "test-device",
): Promise<Authed> {
  const r = await api(base, "POST", "/api/v1/auth/register", {
    body: {
      username,
      password: "password123",
      invite: "TEST-INVITE",
      deviceName,
    },
  });
  if (r.status !== 200) throw new Error(`register failed: ${r.status} ${JSON.stringify(r.json)}`);
  return { token: r.json.token, deviceId: r.json.deviceId };
}

export async function loginUser(
  base: string,
  username: string,
  password = "password123",
  deviceName = "test-device",
): Promise<Authed> {
  const r = await api(base, "POST", "/api/v1/auth/login", {
    body: { username, password, deviceName },
  });
  if (r.status !== 200) throw new Error(`login failed: ${r.status} ${JSON.stringify(r.json)}`);
  return { token: r.json.token, deviceId: r.json.deviceId };
}

/** 协议 §3 条目构造（updated_at 默认 1000，测试自行覆盖） */
export function todoItem(
  uuid: string,
  over: Record<string, unknown> = {},
): Record<string, unknown> {
  return {
    uuid,
    type: "todo",
    date: "2026-12-09",
    title: "",
    desc: "",
    text: `t-${uuid}`,
    done: false,
    time: "",
    remindMinutes: -1,
    deleted: false,
    updated_at: 1000,
    ...over,
  };
}
