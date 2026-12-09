// ============================================================
// 接口测试 · 设备管理（协议 §2）：GET /devices 与 DELETE /devices/{id}
// ============================================================

import { describe, expect, it } from "vitest";
import { api, registerUser, loginUser, withTestServer } from "./helpers.ts";

describe("GET /api/v1/devices", () => {
  it("列出全部在册设备（名称/最近活跃），按注册序", async () => {
    await withTestServer(async (s) => {
      await registerUser(s.base, "alice", "我的台式机");
      const phone = await loginUser(s.base, "alice", "password123", "荣耀手机");
      const r = await api(s.base, "GET", "/api/v1/devices", { token: phone.token });
      expect(r.status).toBe(200);
      expect(r.json.devices).toHaveLength(2);
      expect(r.json.devices[0].name).toBe("我的台式机");
      expect(r.json.devices[1].name).toBe("荣耀手机");
      expect(r.json.devices[1].id).toBe(phone.deviceId);
      expect(typeof r.json.devices[0].lastSeen).toBe("number");
    });
  });

  it("无 token / 坏 token → 401", async () => {
    await withTestServer(async (s) => {
      expect((await api(s.base, "GET", "/api/v1/devices")).status).toBe(401);
      expect((await api(s.base, "GET", "/api/v1/devices", { token: "deadbeef" })).status).toBe(401);
    });
  });
});

describe("DELETE /api/v1/devices/{id}", () => {
  it("吊销目标设备 → 其 token 即刻 401；自身不受影响", async () => {
    await withTestServer(async (s) => {
      const pc = await registerUser(s.base, "alice", "pc");
      const phone = await loginUser(s.base, "alice", "password123", "phone");
      const r = await api(s.base, "DELETE", `/api/v1/devices/${phone.deviceId}`, {
        token: pc.token,
      });
      expect(r.status).toBe(200);
      expect((await api(s.base, "GET", "/api/v1/devices", { token: phone.token })).status).toBe(401);
      // 列表里被吊销设备不再出现
      const list = await api(s.base, "GET", "/api/v1/devices", { token: pc.token });
      expect(list.json.devices).toHaveLength(1);
      expect((await api(s.base, "GET", "/api/v1/devices", { token: pc.token })).status).toBe(200);
    });
  });

  it("不可吊销他人设备（404，不泄露存在性）；自吊销后自身 token 即刻失效", async () => {
    await withTestServer(async (s) => {
      const alice = await registerUser(s.base, "alice");
      const mallory = await registerUser(s.base, "mallory");
      // 他人设备对 alice 不可见 → 404（不泄露存在性）
      expect((await api(s.base, "DELETE", `/api/v1/devices/${mallory.deviceId}`, { token: alice.token })).status).toBe(404);
      // 自吊销 → 200；随后同一 token 已失效 → 401（吊销即时生效的语义本身）
      expect((await api(s.base, "DELETE", `/api/v1/devices/${alice.deviceId}`, { token: alice.token })).status).toBe(200);
      expect((await api(s.base, "GET", "/api/v1/devices", { token: alice.token })).status).toBe(401);
    });
  });

  it("重复吊销（用另一台在册设备发起）→ 404", async () => {
    await withTestServer(async (s) => {
      const pc = await registerUser(s.base, "alice", "pc");
      const phone = await loginUser(s.base, "alice", "password123", "phone");
      expect((await api(s.base, "DELETE", `/api/v1/devices/${phone.deviceId}`, { token: pc.token })).status).toBe(200);
      expect((await api(s.base, "DELETE", `/api/v1/devices/${phone.deviceId}`, { token: pc.token })).status).toBe(404);
    });
  });
});
