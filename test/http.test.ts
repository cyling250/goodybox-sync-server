// ============================================================
// 接口测试 · HTTP 骨架（协议 §1）：健康检查/未知端点/JSON 收口/写体上限
// ============================================================

import { describe, expect, it } from "vitest";
import { api, registerUser, withTestServer } from "./helpers.ts";

describe("GET /api/v1/health", () => {
  it("无鉴权可达 → {ok:true}", async () => {
    await withTestServer(async (s) => {
      const r = await api(s.base, "GET", "/api/v1/health");
      expect(r.status).toBe(200);
      expect(r.json).toEqual({ ok: true });
    });
  });
});

describe("路由收口", () => {
  it("未知端点 → 404（含错误方法）", async () => {
    await withTestServer(async (s) => {
      expect((await api(s.base, "GET", "/api/v1/nope")).status).toBe(404);
      expect((await api(s.base, "DELETE", "/api/v1/health")).status).toBe(404);
    });
  });

  it("坏 JSON 请求体 → 400", async () => {
    await withTestServer(async (s) => {
      const res = await fetch(`${s.base}/api/v1/auth/login`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: "{not-json",
      });
      expect(res.status).toBe(400);
      expect(((await res.json()) as { error: string }).error).toContain("JSON");
    });
  });

  it("空 body 的 POST：register 走参数校验 → 400；login 统一 401（防枚举）", async () => {
    await withTestServer(async (s) => {
      const reg = await fetch(`${s.base}/api/v1/auth/register`, { method: "POST" });
      expect(reg.status).toBe(400);
      const login = await fetch(`${s.base}/api/v1/auth/login`, { method: "POST" });
      expect(login.status).toBe(401);
    });
  });

  it("请求体超限（>1MB）→ 413", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      // 600 条 × ~4KB ≈ 2.4MB，读体阶段即 413（先于 500 条上限的业务校验）
      const big = { items: Array.from({ length: 600 }, (_, i) => ({
        uuid: `u${String(i).padStart(4, "0")}`,
        type: "todo",
        date: "2026-12-09",
        title: "x".repeat(2000),
        desc: "",
        text: "y".repeat(2000),
        done: false,
        time: "",
        remindMinutes: -1,
        deleted: false,
        updated_at: 1000,
      })) };
      const res = await fetch(`${s.base}/api/v1/sync/push`, {
        method: "POST",
        headers: { "content-type": "application/json", authorization: `Bearer ${a.token}` },
        body: JSON.stringify(big),
      });
      expect(res.status).toBe(413);
    });
  });
});
