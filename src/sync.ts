// ============================================================
// 同步域（协议 §3/§4）：游标增量拉取 + 幂等批量推送 + 墓碑清扫。
//
// 语义（协议真源 docs/protocol.md，两端实现以它为准）：
//   * items.rev 账号级单调递增（INSERT 内 MAX+1 子查询原子取号）；
//   * pull 只返回 cursor 之后的变更（rev 升序、limit 分页），含墓碑，
//     每条附 rev（协议 §3 元字段，客户端可忽略）；
//   * push 按 uuid upsert，仅当 updated_at 新于现存记录才应用，逐条回
//     applied；updated_at 晚于服务器当前 5 分钟以上按服务器时间收编
//     （防单端时钟跑偏永久压制对端）；
//   * 墓碑保留 tombstoneKeepDays 天，物理清除由 sweepTombstones 定期执行。
// ============================================================

import type { Route, Ctx } from "./httpd.ts";
import { http400 } from "./auth.ts";
import { nextRev } from "./db.ts";
import type { DatabaseSync } from "node:sqlite";

const kClockClampMs = 5 * 60 * 1000;
const kDefaultLimit = 200;
const kMaxLimit = 500;
const kMaxBatchItems = 500;

export interface SyncItemWire {
  uuid: string;
  type: string;
  date: string;
  title: string;
  desc: string;
  text: string;
  done: boolean;
  time: string;
  remindMinutes: number;
  deleted: boolean;
  updated_at: number;
  /** 服务端返回字段（推送时忽略） */
  rev?: number;
}

// ---- 条目校验与规范化（协议 §3 约定）----

const kDateRe = /^\d{4}-\d{2}-\d{2}$/;
const kTimeRe = /^([01]\d|2[0-3]):[0-5]\d$/;

function isValidDate(s: string): boolean {
  if (!kDateRe.test(s)) return false;
  const d = new Date(`${s}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === s;
}

/** 客户端条目 → 规范形态；非法字段整条拒绝（400），协议 §3 语义 */
export function normalizeItem(raw: unknown): SyncItemWire {
  const o = raw && typeof raw === "object" && !Array.isArray(raw)
    ? (raw as Record<string, unknown>)
    : {};
  const uuid = typeof o.uuid === "string" ? o.uuid : "";
  if (uuid.length === 0 || uuid.length > 64) throw http400("uuid 非法");
  if (o.type !== undefined && o.type !== "todo") throw http400("未知 type");
  const date = typeof o.date === "string" ? o.date : "";
  if (!isValidDate(date)) throw http400("date 非法（需 yyyy-MM-dd 且为有效日期）");
  const text = strField(o.text, 5000);
  const title = strField(o.title, 100);
  const desc = strField(o.desc, 10000);
  const done = o.done === true;
  const time = typeof o.time === "string" ? o.time : "";
  if (time.length > 0 && !kTimeRe.test(time)) throw http400("time 非法（需 HH:mm 或空）");
  const remind = typeof o.remindMinutes === "number" ? Math.trunc(o.remindMinutes) : -1;
  if (!Number.isInteger(remind) || remind < -1 || remind > 720)
    throw http400("remindMinutes 非法（-1/0/1..720）");
  const updated = typeof o.updated_at === "number" && Number.isFinite(o.updated_at)
    ? Math.trunc(o.updated_at)
    : NaN;
  if (!Number.isInteger(updated) || updated < 0) throw http400("updated_at 非法");
  return {
    uuid,
    type: "todo",
    date,
    title,
    desc,
    text,
    done,
    time,
    remindMinutes: remind,
    deleted: o.deleted === true,
    updated_at: updated,
  };
}

function strField(v: unknown, max: number): string {
  const s = typeof v === "string" ? v : "";
  if (s.length > max) throw http400("字段超长");
  return s;
}

/** 时钟收编（协议 §4.2）：晚于服务器 5 分钟以上按服务器时间收编 */
export function clampUpdatedAt(updatedAt: number, nowMs: number): number {
  return updatedAt > nowMs + kClockClampMs ? nowMs : updatedAt;
}

// ---- pull ----

export function pullHandler(ctx: Ctx): { changes: SyncItemWire[]; cursor: number } {
  const cursorRaw = ctx.url.searchParams.get("cursor");
  const limitRaw = ctx.url.searchParams.get("limit");
  const cursor = cursorRaw === null ? 0 : Number(cursorRaw);
  if (!Number.isInteger(cursor) || cursor < 0) throw http400("cursor 非法");
  const limit = limitRaw === null ? kDefaultLimit : Number(limitRaw);
  if (!Number.isInteger(limit) || limit < 1 || limit > kMaxLimit)
    throw http400("limit 非法（1..500）");
  touchSeen(ctx);
  const rows = ctx.db
    .prepare(
      "SELECT uuid, type, date, data, deleted, updated_at, rev FROM items WHERE user_id = ? AND rev > ? ORDER BY rev ASC LIMIT ?",
    )
    .all(ctx.device!.user_id, cursor, limit) as Array<{
    uuid: string;
    type: string;
    date: string;
    data: string;
    deleted: number;
    updated_at: number;
    rev: number;
  }>;
  const changes = rows.map((r) => {
    const d = JSON.parse(r.data) as Partial<SyncItemWire>;
    return {
      uuid: r.uuid,
      type: r.type,
      date: r.date,
      title: d.title ?? "",
      desc: d.desc ?? "",
      text: d.text ?? "",
      done: d.done === true,
      time: d.time ?? "",
      remindMinutes: typeof d.remindMinutes === "number" ? d.remindMinutes : -1,
      deleted: r.deleted === 1,
      updated_at: r.updated_at,
      rev: r.rev,
    };
  });
  const newCursor = rows.length > 0 ? rows[rows.length - 1].rev : cursor;
  return { changes, cursor: newCursor };
}

// ---- push ----

export function pushHandler(ctx: Ctx): { applied: boolean[]; cursor: number } {
  const body = ctx.body as { items?: unknown } | null;
  if (!body || !Array.isArray(body.items)) throw http400("缺少 items 数组");
  if (body.items.length > kMaxBatchItems) throw http400("单批条目超限（500）");
  const nowMs = Date.now();
  const applied: boolean[] = [];
  for (const raw of body.items) {
    const item = normalizeItem(raw);
    item.updated_at = clampUpdatedAt(item.updated_at, nowMs);
    applied.push(applyOne(ctx.db, ctx.device!.user_id, item, nowMs));
  }
  const row = ctx.db
    .prepare("SELECT COALESCE(MAX(rev), 0) AS r FROM items WHERE user_id = ?")
    .get(ctx.device!.user_id) as { r: number };
  touchSeen(ctx);
  return { applied, cursor: row.r };
}

/** 单条 upsert（LWW）：仅当 updated_at 新于现存才应用（占号进 rev 序列） */
function applyOne(
  db: DatabaseSync,
  userId: number,
  item: SyncItemWire,
  nowMs: number,
): boolean {
  const existing = db
    .prepare("SELECT updated_at FROM items WHERE user_id = ? AND uuid = ?")
    .get(userId, item.uuid) as { updated_at: number } | undefined;
  if (existing && item.updated_at <= existing.updated_at) return false;
  const data = JSON.stringify({
    text: item.text,
    title: item.title,
    desc: item.desc,
    done: item.done,
    time: item.time,
    remindMinutes: item.remindMinutes,
  });
  db.prepare(
    `INSERT INTO items (user_id, uuid, type, date, data, deleted, updated_at, rev)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(user_id, uuid) DO UPDATE SET
       type = excluded.type, date = excluded.date, data = excluded.data,
       deleted = excluded.deleted, updated_at = excluded.updated_at, rev = excluded.rev`,
  ).run(
    userId,
    item.uuid,
    item.type,
    item.date,
    data,
    item.deleted ? 1 : 0,
    item.updated_at,
    nextRev(db, userId),
  );
  return true;
}

// ---- 墓碑清扫 ----

/**
 * 物理清除超过保留期的墓碑（协议 §4.1：墓碑保留期后清除）。
 * 返回删除行数。幂等，可任意频率调用。
 */
export function sweepTombstones(
  db: DatabaseSync,
  userId: number,
  nowMs: number,
  keepDays: number,
): number {
  const cutoff = nowMs - keepDays * 24 * 60 * 60 * 1000;
  const r = db
    .prepare("DELETE FROM items WHERE user_id = ? AND deleted = 1 AND updated_at < ?")
    .run(userId, cutoff);
  return Number(r.changes);
}

function touchSeen(ctx: Ctx): void {
  ctx.db
    .prepare("UPDATE devices SET last_seen = ? WHERE id = ?")
    .run(Date.now(), ctx.device!.id);
}

export const syncRoutes: Route[] = [
  { method: "GET", path: "/api/v1/sync/pull", auth: true, handler: pullHandler },
  { method: "POST", path: "/api/v1/sync/push", auth: true, handler: pushHandler },
];

/** 测试/部署工具导出 */
export type { DatabaseSync };
