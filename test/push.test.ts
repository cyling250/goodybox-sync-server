// ============================================================
// 测试 · 推送兜底域（需求书 §5.5）：push/register 接口 + 到期扫描选条
// （发送通道 M4 接荣耀 REST，本文件只验接口面与选条纯逻辑）
// ============================================================

import { describe, expect, it } from "vitest";
import { api, registerUser, todoItem, withTestServer } from "./helpers.ts";
import { pickDueItems, scanAndDispatch, type DuePick } from "../src/push.ts";

describe("POST /api/v1/push/register", () => {
  it("上报 honorToken → ok；同设备重复上报覆盖", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      expect((await api(s.base, "POST", "/api/v1/push/register", {
        token: a.token,
        body: { honorToken: "honor-token-1" },
      })).json).toEqual({ ok: true });
      await api(s.base, "POST", "/api/v1/push/register", {
        token: a.token,
        body: { honorToken: "honor-token-2" },
      });
      const row = s.db
        .prepare("SELECT honor_token FROM push_tokens WHERE user_id = 1")
        .get() as { honor_token: string };
      expect(row.honor_token).toBe("honor-token-2");
    });
  });

  it("缺 token / 空 honorToken → 401 / 400", async () => {
    await withTestServer(async (s) => {
      expect((await api(s.base, "POST", "/api/v1/push/register", {
        body: { honorToken: "t" },
      })).status).toBe(401);
      const a = await registerUser(s.base, "alice");
      expect((await api(s.base, "POST", "/api/v1/push/register", {
        token: a.token,
        body: { honorToken: "" },
      })).status).toBe(400);
    });
  });
});

describe("pickDueItems（到期选条纯函数）", () => {
  const now = new Date("2026-12-09T10:00:00").getTime(); // 本地时区 10:00:00

  it("到期（time − 提前量）落在 (now, now+60s] 才选中", () => {
    const rows = [
      { uuid: "in000001", title: "", text: "10:16 窗口内", time: "10:16", remindMinutes: 15, deleted: false }, // fire 10:01
      { uuid: "out00002", title: "", text: "太晚", time: "10:20", remindMinutes: 15, deleted: false }, // fire 10:05 → 窗口外
      { uuid: "past0003", title: "", text: "已过期", time: "10:00", remindMinutes: 15, deleted: false }, // fire 09:45 → 不补发
      { uuid: "allday04", title: "", text: "全天", time: "", remindMinutes: -1, deleted: false }, // 无时间不参与
      { uuid: "deleted5", title: "", text: "已删", time: "10:16", remindMinutes: 15, deleted: true },
    ];
    const picks = pickDueItems(rows, now, 60_000, 15);
    expect(picks.map((p) => p.uuid)).toEqual(["in000001"]);
    expect(picks[0].title).toBe("10:16 窗口内"); // title 空回退 text
  });

  it("remindMinutes -1 用全局默认；覆盖值按条目", () => {
    const rows = [
      { uuid: "default1", title: "A", text: "", time: "10:16", remindMinutes: -1, deleted: false }, // 15 → 10:01 ✓
      { uuid: "custom02", title: "B", text: "", time: "10:02", remindMinutes: 1, deleted: false }, // 1 → 10:01 ✓
      { uuid: "custom03", title: "C", text: "", time: "10:45", remindMinutes: 0, deleted: false }, // 0=不提前 → 10:45 ✗
    ];
    const picks = pickDueItems(rows, now, 60_000, 15);
    expect(picks.map((p) => p.uuid).sort()).toEqual(["custom02", "default1"]);
  });
});

describe("scanAndDispatch（扫描入口）", () => {
  it("从库中选今日到期条目并派发；明天/删除/全天的选不中", async () => {
    await withTestServer(async (s) => {
      const a = await registerUser(s.base, "alice");
      const now = new Date("2026-12-09T10:00:00").getTime();
      const mk = (uuid: string, date: string, time: string, deleted = false) =>
        todoItem(uuid, { date, time, deleted, updated_at: 1000 });
      await api(s.base, "POST", "/api/v1/sync/push", {
        token: a.token,
        body: { items: [
          mk("due000001", "2026-12-09", "10:16"), // 今日，15min 提前 → fire 10:01 ✓
          mk("tomor001", "2026-12-10", "10:16"), // 明天
          mk("deleted02", "2026-12-09", "10:16", true), // 已删
          mk("allday03", "2026-12-09", ""), // 全天
        ] },
      });
      const sent: DuePick[] = [];
      scanAndDispatch(s.db, now, (p) => sent.push(p));
      expect(sent.map((p) => p.uuid)).toEqual(["due000001"]);
      expect(sent[0].title).toBe("t-due000001");
    });
  });
});
