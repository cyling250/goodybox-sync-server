// ============================================================
// 接口测试 · 账号域（协议 §2）：register / login / logout / password
// + /auth/* 限速。每个接口一组用例，逐个验收。
// ============================================================

import { describe, expect, it } from "vitest";
import { api, registerUser, loginUser, withTestServer } from "./helpers.ts";

describe("POST /api/v1/auth/register", () => {
  it("合法注册 → 200，返回 token 与 deviceId，可直接鉴权", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      expect(a.token).toMatch(/^[0-9a-f]{64}$/);
      expect(a.deviceId).toBeGreaterThan(0);
      const list = await api(s.base, "GET", "/api/v1/devices", { token: a.token });
      expect(list.status).toBe(200);
      expect(list.json.devices).toHaveLength(1);
      expect(list.json.devices[0].name).toBe("test-device");
    });
  });

  it("重复用户名 → 400", async () => {
    await withTestServer(async (s) => {
      await registerUser(s.base, "alice");
      const r = await api(s.base, "POST", "/api/v1/auth/register", {
        body: { username: "alice", password: "password123", invite: "TEST-INVITE" },
      });
      expect(r.status).toBe(400);
    });
  });

  it("邀请码错误 → 403", async () => {
    await withTestServer(async (s) => {
      const r = await api(s.base, "POST", "/api/v1/auth/register", {
        body: { username: "alice", password: "password123", invite: "WRONG" },
      });
      expect(r.status).toBe(403);
    });
  });

  it("服务端未配邀请码 → 注册关闭 403", async () => {
    await withTestServer(
      async (s) => {
        const r = await api(s.base, "POST", "/api/v1/auth/register", {
          body: { username: "alice", password: "password123", invite: "TEST-INVITE" },
        });
        expect(r.status).toBe(403);
      },
      { invites: [] },
    );
  });

  it("非法用户名 / 弱密码 / 缺字段 → 400", async () => {
    await withTestServer(async (s) => {
      const base = { invite: "TEST-INVITE" };
      const cases = [
        { username: "a", password: "password123", ...base }, // 用户名过短
        { username: "bad name!", password: "password123", ...base }, // 非法字符
        { username: "alice", password: "12345", ...base }, // 密码过短
        {}, // 全缺
      ];
      for (const body of cases) {
        const r = await api(s.base, "POST", "/api/v1/auth/register", { body });
        expect(r.status).toBe(400);
      }
      // 缺邀请码 = 未过邀请门槛 → 403（与邀请码错误同路，协议 §1）
      expect((await api(s.base, "POST", "/api/v1/auth/register", {
        body: { username: "alice", password: "password123" },
      })).status).toBe(403);
    });
  });
});

describe("POST /api/v1/auth/login", () => {
  it("正确凭据 → 200 新 token（与注册 token 独立，各自可用）", async () => {
    await withTestServer(async (s) => {
      const reg = await registerUser(s.base, "alice", "phone-a");
      const login = await loginUser(s.base, "alice", "password123", "phone-b");
      expect(login.token).not.toBe(reg.token);
      for (const t of [reg.token, login.token]) {
        const r = await api(s.base, "GET", "/api/v1/devices", { token: t });
        expect(r.status).toBe(200);
      }
    });
  });

  it("密码错误 / 用户不存在 → 一律 401（不区分，防枚举）", async () => {
    await withTestServer(async (s) => {
      await registerUser(s.base, "alice");
      expect((await api(s.base, "POST", "/api/v1/auth/login", {
        body: { username: "alice", password: "wrong-password" },
      })).status).toBe(401);
      expect((await api(s.base, "POST", "/api/v1/auth/login", {
        body: { username: "nobody", password: "password123" },
      })).status).toBe(401);
    });
  });
});

describe("POST /api/v1/auth/logout", () => {
  it("登出后旧 token 立即失效（401），其他设备不受影响", async () => {
    await withTestServer(async (s) => {
      const reg = await registerUser(s.base, "alice", "pc");
      const login = await loginUser(s.base, "alice", "password123", "phone");
      expect((await api(s.base, "POST", "/api/v1/auth/logout", { token: login.token })).status).toBe(200);
      expect((await api(s.base, "GET", "/api/v1/devices", { token: login.token })).status).toBe(401);
      expect((await api(s.base, "GET", "/api/v1/devices", { token: reg.token })).status).toBe(200);
    });
  });
});

describe("POST /api/v1/auth/password", () => {
  it("改密 → 其他会话全吊销，当前设备换发新 token", async () => {
    await withTestServer(async (s) => {
      const pc = await registerUser(s.base, "alice", "pc");
      const phone = await loginUser(s.base, "alice", "password123", "phone");
      const r = await api(s.base, "POST", "/api/v1/auth/password", {
        token: pc.token,
        body: { oldPassword: "password123", newPassword: "newpassword456" },
      });
      expect(r.status).toBe(200);
      const newToken = r.json.token as string;
      expect(newToken).not.toBe(pc.token);
      // 旧 pc token 失效（轮换）
      expect((await api(s.base, "GET", "/api/v1/devices", { token: pc.token })).status).toBe(401);
      // 其他设备（phone）被吊销
      expect((await api(s.base, "GET", "/api/v1/devices", { token: phone.token })).status).toBe(401);
      // 新 token 可用；旧密码不能再登录，新密码可以（loginUser 内部断言 200）
      expect((await api(s.base, "GET", "/api/v1/devices", { token: newToken })).status).toBe(200);
      expect((await api(s.base, "POST", "/api/v1/auth/login", {
        body: { username: "alice", password: "password123" },
      })).status).toBe(401);
      await loginUser(s.base, "alice", "newpassword456", "again");
    });
  });

  it("旧密码错误 → 403；新密码过短 → 400", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      expect((await api(s.base, "POST", "/api/v1/auth/password", {
        token: a.token,
        body: { oldPassword: "wrong", newPassword: "newpassword456" },
      })).status).toBe(403);
      expect((await api(s.base, "POST", "/api/v1/auth/password", {
        token: a.token,
        body: { oldPassword: "password123", newPassword: "123" },
      })).status).toBe(400);
    });
  });
});

describe("/auth/* 限速（10 次/分钟/IP）", () => {
  it("第 11 次 429；非 auth 端点不受影响", async () => {
    await withTestServer(async (s) => {
      const body = { username: "nobody", password: "password123" };
      for (let i = 0; i < 10; i += 1) {
        const r = await api(s.base, "POST", "/api/v1/auth/login", { body });
        expect(r.status).toBe(401); // 401 也计入配额
      }
      const blocked = await api(s.base, "POST", "/api/v1/auth/login", { body });
      expect(blocked.status).toBe(429);
      // 非 /auth/* 端点不限速：health 正常
      expect((await api(s.base, "GET", "/api/v1/health")).status).toBe(200);
    });
  });
});
