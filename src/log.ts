// ============================================================
// 结构化日志（单行 JSON → logs/ 按天分文件 + stderr 镜像）。
// 纪律（需求书 §5.6）：不记密码、不记 token、不记请求体——调用方传入什么
// 就落什么，敏感字段在上层拆掉后再调。
// ============================================================

import { appendFileSync, mkdirSync } from "node:fs";
import { join } from "node:path";

let logDir: string | null = null;

export function initLog(dir: string): void {
  logDir = dir;
  mkdirSync(dir, { recursive: true });
}

function dayKey(d: Date): string {
  const p = (n: number, w = 2) => String(n).padStart(w, "0");
  return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}`;
}

export function log(event: string, fields: Record<string, unknown> = {}): void {
  const line = JSON.stringify({ ts: new Date().toISOString(), event, ...fields });
  process.stderr.write(line + "\n");
  if (logDir) {
    try {
      appendFileSync(join(logDir, `server-${dayKey(new Date())}.jsonl`), line + "\n");
    } catch {
      // 日志写失败不阻断服务（磁盘满等），stderr 已有镜像
    }
  }
}
