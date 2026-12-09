// ============================================================
// 接口测试 · 同步域（协议 §4）：pull / push 全语义——LWW、游标增量、
// 分页、时钟收编、墓碑、参数校验、双客户端对拍（需求书 M2 验收口径）。
// ============================================================

import { describe, expect, it } from "vitest";
import {
  api,
  registerUser,
  loginUser,
  todoItem,
  withTestServer,
  type Authed,
} from "./helpers.ts";
import { sweepTombstones } from "../src/sync.ts";

async function twoClients(s: { base: string }): Promise<[Authed, Authed]> {
  await registerUser(s.base, "alice");
  const desktop = await loginUser(s.base, "alice", "password123", "desktop");
  const phone = await loginUser(s.base, "alice", "password123", "phone");
  return [desktop, phone];
}

describe("POST /api/v1/sync/push", () => {
  it("新条目全 applied；逐条 applied 与请求一一对应", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      const r = await api(s.base, "POST", "/api/v1/sync/push", {
        token: a.token,
        body: { items: [todoItem("aaa11111"), todoItem("bbb22222", { updated_at: 2000 })] },
      });
      expect(r.status).toBe(200);
      expect(r.json.applied).toEqual([true, true]);
      expect(r.json.cursor).toBeGreaterThanOrEqual(2);
    });
  });

  it("LWW：updated_at 不新于现存 → applied:false，内容不被覆盖", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: a.token,
        body: { items: [todoItem("aaa11111", { text: "新版", updated_at: 2000 })] },
      });
      const r = await api(s.base, "POST", "/api/v1/sync/push", {
        token: a.token,
        body: { items: [todoItem("aaa11111", { text: "旧版", updated_at: 1000 })] },
      });
      expect(r.json.applied).toEqual([false]);
      const pull = await api(s.base, "GET", "/api/v1/sync/pull?cursor=0", { token: a.token });
      expect(pull.json.changes[0].text).toBe("新版");
    });
  });

  it("时钟收编：updated_at 晚于服务器 5 分钟以上 → 按服务器时间收编", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      const ahead = Date.now() + 10 * 60 * 1000;
      const r = await api(s.base, "POST", "/api/v1/sync/push", {
        token: a.token,
        body: { items: [todoItem("aaa11111", { updated_at: ahead })] },
      });
      expect(r.json.applied).toEqual([true]);
      const pull = await api(s.base, "GET", "/api/v1/sync/pull?cursor=0", { token: a.token });
      const clamped = pull.json.changes[0].updated_at as number;
      expect(clamped).toBeLessThan(ahead);
      expect(Math.abs(clamped - Date.now())).toBeLessThan(30_000);
    });
  });

  it("非法条目整批拒绝（400）：坏 uuid/date/type/time/remind/updated_at 与超批", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      const cases = [
        [todoItem("")], // uuid 空
        [todoItem("x", { date: "2026-13-40" })], // 日期非法
        [todoItem("x", { date: "not-a-date" })],
        [todoItem("x", { type: "memo" })], // 未知 type
        [todoItem("x", { time: "25:00" })],
        [todoItem("x", { remindMinutes: 800 })], // 超上界（合法域 -1/0/1..720）
        [todoItem("x", { remindMinutes: -2 })], // 越下界
        [todoItem("x", { updated_at: -1 })],
        [{ uuid: "x", type: "todo", date: "2026-12-09" }], // 缺 updated_at
      ];
      for (const items of cases) {
        const r = await api(s.base, "POST", "/api/v1/sync/push", { token: a.token, body: { items } });
        expect(r.status).toBe(400);
      }
      // 缺 items 数组
      expect((await api(s.base, "POST", "/api/v1/sync/push", { token: a.token, body: {} })).status).toBe(400);
      // 超批（501 条）
      const big = Array.from({ length: 501 }, (_, i) => todoItem(`u${i}`));
      expect((await api(s.base, "POST", "/api/v1/sync/push", { token: a.token, body: { items: big } })).status).toBe(400);
    });
  });

  it("缺 token → 401", async () => {
    await withTestServer(async (s) => {
      const r = await api(s.base, "POST", "/api/v1/sync/push", { body: { items: [] } });
      expect(r.status).toBe(401);
    });
  });
});

describe("GET /api/v1/sync/pull", () => {
  it("游标增量：只返回 cursor 之后的变更，rev 升序，附 rev 元字段", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: a.token,
        body: { items: [todoItem("aaa11111", { updated_at: 1000 })] },
      });
      const p1 = await api(s.base, "GET", "/api/v1/sync/pull?cursor=0", { token: a.token });
      expect(p1.json.changes).toHaveLength(1);
      const c1 = p1.json.cursor as number;
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: a.token,
        body: { items: [todoItem("bbb22222", { updated_at: 1000 })] },
      });
      const p2 = await api(s.base, "GET", `/api/v1/sync/pull?cursor=${c1}`, { token: a.token });
      expect(p2.json.changes).toHaveLength(1);
      expect(p2.json.changes[0].uuid).toBe("bbb22222");
      expect(p2.json.changes[0].rev).toBeGreaterThan(c1);
    });
  });

  it("分页：limit=1 逐页走完；游标超过最大 rev → 空页且 cursor 不动", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: a.token,
        body: {
          items: [
            todoItem("aaa11111"),
            todoItem("bbb22222"),
            todoItem("ccc33333"),
          ],
        },
      });
      const seen: string[] = [];
      let cursor = 0;
      for (let i = 0; i < 10; i += 1) {
        const r = await api(s.base, "GET", `/api/v1/sync/pull?cursor=${cursor}&limit=1`, {
          token: a.token,
        });
        if (r.json.changes.length === 0) break;
        for (const ch of r.json.changes) seen.push(ch.uuid);
        cursor = r.json.cursor;
      }
      expect(seen).toHaveLength(3);
      const beyond = await api(s.base, "GET", `/api/v1/sync/pull?cursor=999999`, {
        token: a.token,
      });
      expect(beyond.json.changes).toEqual([]);
      expect(beyond.json.cursor).toBe(999999);
    });
  });

  it("墓碑：deleted 条目照常下发；清扫过期后不再出现", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: a.token,
        body: { items: [todoItem("aaa11111", { deleted: true })] },
      });
      const p = await api(s.base, "GET", "/api/v1/sync/pull?cursor=0", { token: a.token });
      expect(p.json.changes[0].deleted).toBe(true);
      // 清扫（keepDays=0 → 全删；首注册用户 id=1）：物理清除后不再下发
      expect(sweepTombstones(s.db, 1, Date.now(), 0)).toBe(1);
      const p2 = await api(s.base, "GET", "/api/v1/sync/pull?cursor=0", { token: a.token });
      expect(p2.json.changes).toEqual([]);
    });
  });

  it("多用户隔离：B 拉不到 A 的条目", async () => {
    await withTestServer(async (s) => {
      const alice = await registerUser(s.base, "alice");
      const bob = await registerUser(s.base, "bob");
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: alice.token,
        body: { items: [todoItem("aaa11111")] },
      });
      const r = await api(s.base, "GET", "/api/v1/sync/pull?cursor=0", { token: bob.token });
      expect(r.json.changes).toEqual([]);
    });
  });
});

describe("参数校验（pull）", () => {
  it("cursor/limit 非法 → 400", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      for (const q of ["cursor=abc", "cursor=-1", "limit=0", "limit=501", "limit=1.5"]) {
        const r = await api(s.base, "GET", `/api/v1/sync/pull?${q}`, { token: a.token });
        expect(r.status).toBe(400);
      }
    });
  });
});

describe("双客户端对拍（需求书 M2 验收：脚本模拟第二客户端）", () => {
  it("桌面推送 → 手机拉取可见；手机改 → 桌面旧版本被 LWW 压制并回拉", async () => {
    await withTestServer(async (s) => {
      const [desktop, phone] = await twoClients(s);
      // ① 桌面推送新条目
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: desktop.token,
        body: { items: [todoItem("job00001", { text: "桌面写的", updated_at: 1000 })] },
      });
      // ② 手机拉取 → 可见
      const p1 = await api(s.base, "GET", "/api/v1/sync/pull?cursor=0", { token: phone.token });
      expect(p1.json.changes.map((c: any) => c.uuid)).toContain("job00001");
      // ③ 手机完成它（更大 updated_at 推送）
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: phone.token,
        body: { items: [todoItem("job00001", { done: true, updated_at: 5000 })] },
      });
      // ④ 桌面拿旧版本推送 → applied:false（服务端已有更新版本）
      const r4 = await api(s.base, "POST", "/api/v1/sync/push", {
        token: desktop.token,
        body: { items: [todoItem("job00001", { done: false, updated_at: 2000 })] },
      });
      expect(r4.json.applied).toEqual([false]);
      // ⑤ 桌面回拉 → 拿到手机的完成态
      const p5 = await api(s.base, "GET", "/api/v1/sync/pull?cursor=0", { token: desktop.token });
      const job = p5.json.changes.find((c: any) => c.uuid === "job00001");
      expect(job.done).toBe(true);
      // ⑥ 桌面用「编辑晚于手机」的版本推送 → 胜出（LWW 本地新者胜）
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: desktop.token,
        body: { items: [todoItem("job00001", { done: false, text: "桌面改回", updated_at: 9000 })] },
      });
      const p7 = await api(s.base, "GET", "/api/v1/sync/pull?cursor=0", { token: phone.token });
      const job2 = p7.json.changes.find((c: any) => c.uuid === "job00001");
      expect(job2.done).toBe(false);
      expect(job2.text).toBe("桌面改回");
    });
  });

  it("桌面删除 → 墓碑下发；手机拉取后同样删除", async () => {
    await withTestServer(async (s) => {
      const [desktop, phone] = await twoClients(s);
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: desktop.token,
        body: { items: [todoItem("gone00001", { updated_at: 1000 })] },
      });
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: desktop.token,
        body: { items: [todoItem("gone00001", { deleted: true, updated_at: 2000 })] },
      });
      const p = await api(s.base, "GET", "/api/v1/sync/pull?cursor=0", { token: phone.token });
      const gone = p.json.changes.find((c: any) => c.uuid === "gone00001");
      expect(gone.deleted).toBe(true);
    });
  });
});
