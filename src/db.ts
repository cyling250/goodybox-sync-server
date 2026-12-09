// ============================================================
// SQLite 主库（node:sqlite，Node 24 内置零依赖，对齐 gah src/db）。
// 表结构（需求书 §5.2）：users / devices / items / push_tokens / meta。
// items.rev = 账号级单调递增（pull 游标依据）；token 只存哈希。
// ============================================================

import { DatabaseSync } from "node:sqlite";
import { mkdirSync } from "node:fs";
import { dirname } from "node:path";

export interface UserRow {
  id: number;
  username: string;
  pass_hash: string;
  created_at: number;
}

export interface DeviceRow {
  id: number;
  user_id: number;
  name: string;
  token_hash: string;
  created_at: number;
  last_seen: number;
  revoked: number;
}

export interface ItemRow {
  user_id: number;
  uuid: string;
  type: string;
  date: string;
  data: string; // JSON：text/title/desc/done/time/remindMinutes（deleted/updated_at 在列上）
  deleted: number;
  updated_at: number;
  rev: number;
}

export function openDatabase(path: string): DatabaseSync {
  mkdirSync(dirname(path), { recursive: true });
  const db = new DatabaseSync(path);
  // WAL：读写并发不互斥（push 扫描与 API 并存）；synchronous NORMAL 折中
  db.exec("PRAGMA journal_mode = WAL");
  db.exec("PRAGMA foreign_keys = ON");
  initSchema(db);
  return db;
}

function initSchema(db: DatabaseSync): void {
  db.exec(`
    CREATE TABLE IF NOT EXISTS users (
      id         INTEGER PRIMARY KEY AUTOINCREMENT,
      username   TEXT NOT NULL UNIQUE,
      pass_hash  TEXT NOT NULL,
      created_at INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS devices (
      id         INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      name       TEXT NOT NULL,
      token_hash TEXT NOT NULL UNIQUE,
      created_at INTEGER NOT NULL,
      last_seen  INTEGER NOT NULL,
      revoked    INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS items (
      user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      uuid       TEXT NOT NULL,
      type       TEXT NOT NULL DEFAULT 'todo',
      date       TEXT NOT NULL,
      data       TEXT NOT NULL,
      deleted    INTEGER NOT NULL DEFAULT 0,
      updated_at INTEGER NOT NULL,
      rev        INTEGER NOT NULL,
      PRIMARY KEY (user_id, uuid)
    );
    CREATE INDEX IF NOT EXISTS idx_items_rev ON items(user_id, rev);
    CREATE TABLE IF NOT EXISTS push_tokens (
      user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      device_id   INTEGER NOT NULL,
      honor_token TEXT NOT NULL,
      updated_at  INTEGER NOT NULL,
      PRIMARY KEY (user_id, device_id)
    );
    CREATE TABLE IF NOT EXISTS meta (
      key   TEXT PRIMARY KEY,
      value TEXT NOT NULL
    );
  `);
}

/** 账号级下一个 rev（单语句原子：MAX+1 子查询，单写者 SQLite 下无竞态） */
export function nextRev(db: DatabaseSync, userId: number): number {
  const row = db
    .prepare("SELECT COALESCE(MAX(rev), 0) + 1 AS r FROM items WHERE user_id = ?")
    .get(userId) as { r: number };
  return row.r;
}
