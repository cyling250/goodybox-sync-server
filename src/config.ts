// ============================================================
// 配置（环境变量唯一来源，凭据零硬编码零入仓——需求书 §5.3/§9）。
// 全部可选：缺省即本地开发形态（http + ./data）。
// ============================================================

export interface Config {
  /** 监听端口（部署机 443 直用；本地开发默认 8080） */
  port: number;
  /** 数据目录（SQLite 主库、backup/ 子目录） */
  dataDir: string;
  /** 日志目录 */
  logDir: string;
  /** 邀请码白名单（逗号分隔；空 = 注册关闭，防公网扫描） */
  invites: string[];
  /** TLS 证书/私钥（两者齐备 → node:https 直出；缺省 = http 本地开发） */
  tlsCert: string | null;
  tlsKey: string | null;
  /** 备份保留天数（每日 VACUUM INTO 快照，超期删除） */
  backupKeepDays: number;
  /** 墓碑保留天数（物理清除） */
  tombstoneKeepDays: number;
}

function num(v: string | undefined, fallback: number): number {
  const n = v === undefined ? NaN : Number(v);
  return Number.isFinite(n) && n > 0 ? n : fallback;
}

function splitInvites(v: string | undefined): string[] {
  return (v ?? "")
    .split(",")
    .map((s) => s.trim())
    .filter((s) => s.length > 0);
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): Config {
  const dataDir = env.GOODYBOX_SYNC_DATA_DIR?.trim() || "data";
  const tlsCert = env.GOODYBOX_SYNC_TLS_CERT?.trim() || null;
  const tlsKey = env.GOODYBOX_SYNC_TLS_KEY?.trim() || null;
  return {
    port: num(env.GOODYBOX_SYNC_PORT, 8080),
    dataDir,
    logDir: env.GOODYBOX_SYNC_LOG_DIR?.trim() || `${dataDir}/logs`,
    invites: splitInvites(env.GOODYBOX_SYNC_INVITE),
    // 两者必须齐备才走 TLS：只给一张 = 配置缺失，按 http 启动并在启动日志告警
    tlsCert: tlsCert && tlsKey ? tlsCert : null,
    tlsKey: tlsCert && tlsKey ? tlsKey : null,
    backupKeepDays: num(env.GOODYBOX_SYNC_BACKUP_KEEP_DAYS, 14),
    tombstoneKeepDays: num(env.GOODYBOX_SYNC_TOMBSTONE_KEEP_DAYS, 90),
  };
}
