// ============================================================
// goodybox-sync-server 入口：配置 → 数据库 → 路由装配 → 监听 → 三个周期
// 任务（墓碑清扫每小时 / 快照备份每天 / 推送兜底扫描每分钟）。
// 信号收口：SIGINT/SIGTERM 优雅关停（关监听 → 关库）。
// 跑法：node src/main.ts（Node 24 原生 TS，无编译步骤，对齐 gah）。
// ============================================================

import { mkdirSync } from "node:fs";
import { join, resolve } from "node:path";
import { loadConfig } from "./config.ts";
import { initLog, log } from "./log.ts";
import { openDatabase } from "./db.ts";
import { createAppServer, type Route } from "./httpd.ts";
import { authRoutes } from "./auth.ts";
import { syncRoutes, sweepTombstones } from "./sync.ts";
import { pushRoutes, scanAndDispatch } from "./push.ts";
import { runBackup } from "./backup.ts";

const config = loadConfig();
const dataDir = resolve(config.dataDir);
mkdirSync(dataDir, { recursive: true });
initLog(resolve(config.logDir));

const DB_PATH = join(dataDir, "goodybox-sync.db");
const db = openDatabase(DB_PATH);
const routes: Route[] = [...authRoutes, ...syncRoutes, ...pushRoutes];
const server = createAppServer({ config, db, routes });

if (!config.tlsCert) {
  log("startup_warn", {
    message:
      "TLS 未配置（GOODYBOX_SYNC_TLS_CERT/KEY 缺省），以明文 http 启动——仅限本地开发，部署必须配 TLS",
  });
}
server.listen(config.port, () => {
  log("listening", { port: config.port, tls: config.tlsCert !== null, dataDir });
});

// ---- 周期任务 ----

function sweepAll(): void {
  const users = db.prepare("SELECT id FROM users").all() as Array<{ id: number }>;
  for (const u of users) {
    const removed = sweepTombstones(db, u.id, Date.now(), config.tombstoneKeepDays);
    if (removed > 0) log("tombstone_swept", { userId: u.id, removed });
  }
}

function backupNow(): void {
  const target = runBackup(db, join(dataDir, "backup"), config.backupKeepDays, Date.now());
  log("backup_done", { target });
}

const sweepTimer = setInterval(sweepAll, 60 * 60 * 1000);
const backupTimer = setInterval(backupNow, 24 * 60 * 60 * 1000);
const pushScanTimer = setInterval(() => {
  scanAndDispatch(db, Date.now(), (pick) => {
    // M4 前无荣耀凭据：只记日志可见（sender 注入点见 src/push.ts 头注）
    log("push_due", { uuid: pick.uuid, title: pick.title, body: pick.body });
  });
}, 60 * 1000);
sweepTimer.unref?.();
backupTimer.unref?.();
pushScanTimer.unref?.();

// 启动即各跑一轮（清陈账 + 当天首份快照）
sweepAll();
backupNow();

function shutdown(): void {
  log("shutdown", {});
  server.close();
  db.close();
  process.exit(0);
}
process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
