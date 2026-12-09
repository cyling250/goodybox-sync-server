// ============================================================
// 每日快照备份（需求书 §5.6）：VACUUM INTO 出一致性快照文件，按保留
// 天数轮换。恢复流程：停服 → 用快照覆盖 data/goodybox-sync.db → 起服
// （docs/deploy.md，M1 上机演练一次）。
// ============================================================

import { mkdirSync, readdirSync, rmSync, statSync } from "node:fs";
import { join } from "node:path";
import type { DatabaseSync } from "node:sqlite";

const kFileRe = /^backup-(\d{8}-\d{6})\.db$/;

/** 快照 + 轮换，返回快照文件路径。幂等；目录自动创建 */
export function runBackup(
  db: DatabaseSync,
  backupDir: string,
  keepDays: number,
  nowMs: number,
): string {
  mkdirSync(backupDir, { recursive: true });
  const d = new Date(nowMs);
  const p = (n: number, w = 2) => String(n).padStart(w, "0");
  const stamp = `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}-${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}`;
  const target = join(backupDir, `backup-${stamp}.db`);
  // VACUUM INTO：SQL 级在线备份（一致性快照，不锁写）；路径含自身生成的时间戳，
  // 单引号转义兜底防路径意外字符
  db.exec(`VACUUM INTO '${target.replaceAll("'", "''")}'`);
  pruneBackups(backupDir, keepDays, nowMs);
  return target;
}

/** 删除超保留期的旧快照（只动 backup-*.db 命名，其他文件不碰） */
export function pruneBackups(backupDir: string, keepDays: number, nowMs: number): number {
  let removed = 0;
  let names: string[] = [];
  try {
    names = readdirSync(backupDir);
  } catch {
    return 0; // 目录不存在 = 无可清
  }
  const cutoff = nowMs - keepDays * 24 * 60 * 60 * 1000;
  for (const name of names) {
    if (!kFileRe.test(name)) continue;
    const full = join(backupDir, name);
    try {
      if (statSync(full).mtimeMs < cutoff) {
        rmSync(full);
        removed += 1;
      }
    } catch {
      // 单文件失败不阻断其余清理
    }
  }
  return removed;
}
