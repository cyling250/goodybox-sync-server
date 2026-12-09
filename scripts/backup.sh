#!/usr/bin/env bash
# ============================================================
# 手动/CRON 快照备份（需求书 §5.6：每日 cron，保留 14 天）。
# 部署机 crontab 示例（systemd timer 亦可）：
#   30 3 * * * /opt/goodybox-sync/scripts/backup.sh >> /opt/goodybox-sync/logs/backup.log 2>&1
# 依赖：node ≥24（经 src/backup.ts 的 VACUUM INTO，无需 sqlite3 CLI）。
# ============================================================
set -euo pipefail

APP_DIR="/opt/goodybox-sync"
cd "$APP_DIR"

node -e '
import("./src/backup.ts").then(async ({ runBackup }) => {
  const { openDatabase } = await import("./src/db.ts");
  const { loadConfig } = await import("./src/config.ts");
  const config = loadConfig();
  const { join, resolve } = await import("node:path");
  const db = openDatabase(join(resolve(config.dataDir), "goodybox-sync.db"));
  const target = runBackup(db, join(resolve(config.dataDir), "backup"),
                           config.backupKeepDays, Date.now());
  console.log("backup done:", target);
  db.close();
});
'
