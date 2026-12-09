// ============================================================
// 推送兜底域（需求书 §5.5 / M4 联调）：
//   * POST /push/register：移动端上报荣耀推送 token（鉴权路由）；
//   * 每分钟扫描：到点（date+time − remindMinutes 提前量，-1 按全局默认）
//     落在下一分钟窗口且未删除的条目 → 经荣耀 Push 服务端 REST 下发。
//
// M4 边界：荣耀凭据（AppID/AppSecret/OAuth）经环境变量注入，未配置时
// 扫描只选条目不发通知（日志可见），sender 预留注入点——真通道接入在
// 荣耀开发者账号就绪后补，接口面（本文件的路由与选条逻辑）先落+先测。
// 时区口径：条目 date/time 按服务器本地时区解释（部署手册要求 CVM 时区
// 与用户一致，Asia/Shanghai）。
// ============================================================

import type { Route, Ctx } from "./httpd.ts";
import { http400 } from "./auth.ts";

export interface DuePick {
  uuid: string;
  title: string;
  body: string;
}

/** date(yyyy-MM-dd) + time(HH:mm) → 服务器本地时区 epoch ms；time 空 = 全天不参与 */
export function dueTimeMs(date: string, time: string): number | null {
  if (!time) return null;
  const t = Date.parse(`${date}T${time}:00`);
  return Number.isNaN(t) ? null : t;
}

/** 服务器本地日期串（yyyy-MM-dd）——扫描器按「今天」过滤条目 */
export function localDateStr(nowMs: number): string {
  const d = new Date(nowMs);
  const p = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

/**
 * 选出「到期落在 (now, now+windowMs]」的待发条目（含提前量折算，纯函数可单测）。
 * 调用方必须已按「date=今天」过滤行（scanAndDispatch 的 WHERE 口径）；
 * deleted/空 time 跳过；remindMinutes -1 用全局默认提前量。
 */
export function pickDueItems(
  rows: Array<{
    uuid: string;
    title: string;
    text: string;
    time: string;
    remindMinutes: number;
    deleted: boolean;
  }>,
  nowMs: number,
  windowMs: number,
  defaultRemindMinutes: number,
): DuePick[] {
  const picks: DuePick[] = [];
  for (const r of rows) {
    if (r.deleted || !r.time) continue;
    const due = dueTimeMs(localDateStr(nowMs), r.time);
    if (due === null) continue;
    const lead = r.remindMinutes >= 0 ? r.remindMinutes : defaultRemindMinutes;
    const fireAt = due - lead * 60 * 1000;
    if (fireAt > nowMs && fireAt <= nowMs + windowMs) {
      picks.push({ uuid: r.uuid, title: r.title || r.text, body: r.text });
    }
  }
  return picks;
}

/** 扫描入口（main 每分钟调）：查库 → 选条 → 发送（无凭据则只记日志）。
 *  time/title 等业务字段都在 data JSON 内（列上只有 uuid/date/deleted）。 */
export function scanAndDispatch(
  db: import("node:sqlite").DatabaseSync,
  nowMs: number,
  dispatch: (pick: DuePick) => void,
): DuePick[] {
  const today = localDateStr(nowMs);
  const rows = db
    .prepare(
      "SELECT uuid, data FROM items WHERE type = 'todo' AND date = ? AND deleted = 0",
    )
    .all(today) as Array<{ uuid: string; data: string }>;
  const mapped = rows.map((r) => {
    const d = JSON.parse(r.data) as {
      title?: string;
      text?: string;
      time?: string;
      remindMinutes?: number;
    };
    return {
      uuid: r.uuid,
      title: d.title ?? "",
      text: d.text ?? "",
      time: d.time ?? "",
      remindMinutes: d.remindMinutes ?? -1,
      deleted: false,
    };
  });
  const picks = pickDueItems(mapped, nowMs, 60_000, 15);
  for (const p of picks) dispatch(p);
  return picks;
}

export const pushRoutes: Route[] = [
  {
    method: "POST",
    path: "/api/v1/push/register",
    auth: true,
    handler: (ctx: Ctx) => {
      const body = ctx.body as { honorToken?: unknown } | null;
      const token = typeof body?.honorToken === "string" ? body.honorToken : "";
      if (token.length === 0 || token.length > 4096) throw http400("honorToken 非法");
      ctx.db
        .prepare(
          `INSERT INTO push_tokens (user_id, device_id, honor_token, updated_at) VALUES (?, ?, ?, ?)
           ON CONFLICT(user_id, device_id) DO UPDATE SET honor_token = excluded.honor_token, updated_at = excluded.updated_at`,
        )
        .run(ctx.device!.user_id, ctx.device!.id, token, Date.now());
      return { ok: true };
    },
  },
];
