// ============================================================
// 测试 · 备份域（需求书 §5.6）：VACUUM INTO 快照一致性 + 保留期轮换
// ============================================================

import { describe, expect, it } from "vitest";
import { existsSync, mkdirSync, readdirSync, utimesSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { mkdtempSync } from "node:fs";
import { openDatabase } from "../src/db.ts";
import { runBackup, pruneBackups } from "../src/backup.ts";

describe("runBackup", () => {
  it("快照文件可独立打开且数据一致（VACUUM INTO 在线备份）", () => {
    const dir = mkdtempSync(join(tmpdir(), "goodybox-sync-bak-"));
    const db = openDatabase(join(dir, "main.db"));
    db.prepare(
      "INSERT INTO users (username, pass_hash, created_at) VALUES (?, ?, ?)",
    ).run("alice", "s1$00$00", 1000);
    const target = runBackup(db, join(dir, "backup"), 14, Date.now());
    expect(existsSync(target)).toBe(true);

    const snap = openDatabase(target); // 快照独立可读
    const row = snap.prepare("SELECT username FROM users").get() as { username: string };
    expect(row.username).toBe("alice");
    snap.close();
    db.close();
  });

  it("轮换：超保留期旧快照被删，新快照保留", () => {
    const dir = mkdtempSync(join(tmpdir(), "goodybox-sync-bak-"));
    const db = openDatabase(join(dir, "main.db"));
    const backupDir = join(dir, "backup");
    mkdirSync(backupDir, { recursive: true }); // 伪照文件先建目录
    // 伪造成 30 天前的旧快照
    const old = join(backupDir, "backup-20200101-000000.db");
    writeFileSync(old, "fake");
    const stale = new Date(Date.now() - 30 * 24 * 60 * 60 * 1000);
    utimesSync(old, stale, stale);
    // 保留期内的一份
    const keep = join(backupDir, "backup-20200102-000000.db");
    writeFileSync(keep, "fake");

    const target = runBackup(db, backupDir, 14, Date.now());
    expect(existsSync(target)).toBe(true);
    expect(existsSync(old)).toBe(false); // 超期被清
    expect(existsSync(keep)).toBe(true); // 保留期内不动
    db.close();
  });

  it("pruneBackups 只动 backup-*.db 命名", () => {
    const dir = mkdtempSync(join(tmpdir(), "goodybox-sync-bak-"));
    const foreign = join(dir, "important.txt");
    writeFileSync(foreign, "keep me");
    expect(pruneBackups(dir, 0, Date.now())).toBe(0);
    expect(existsSync(foreign)).toBe(true);
    expect(readdirSync(dir).length).toBe(1);
  });
});
