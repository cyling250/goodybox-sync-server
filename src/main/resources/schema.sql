-- ============================================================
-- GoodyBox Sync 数据库 schema（MySQL 方言，H2 MODE=MySQL 同源可用）。
-- 全部时刻列统一 BIGINT epoch 毫秒（与协议 updated_at 同口径，免时区歧义）。
-- ------------------------------------------------------------
-- users        账号（一期实际单用户，表结构按多用户设计）
-- devices      登录设备与 token（只存哈希；revoked=吊销）
-- sync_items   同步条目主表：rev 全账号单调递增（pull 游标依据，唯一约束兜底取号竞态）
-- login_logs   登录审计日志（注册/登录/登出/改密与限速拒绝，保留 90 天）
-- ============================================================

CREATE TABLE IF NOT EXISTS users (
  id         BIGINT       NOT NULL AUTO_INCREMENT,
  username   VARCHAR(32)  NOT NULL,
  pass_hash  VARCHAR(256) NOT NULL,
  created_at BIGINT       NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_users_username UNIQUE (username)
);

CREATE TABLE IF NOT EXISTS devices (
  id         BIGINT       NOT NULL AUTO_INCREMENT,
  user_id    BIGINT       NOT NULL,
  name       VARCHAR(64)  NOT NULL,
  token_hash VARCHAR(64)  NOT NULL,
  created_at BIGINT       NOT NULL,
  last_seen  BIGINT       NOT NULL,
  revoked    TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  CONSTRAINT uk_devices_token UNIQUE (token_hash)
);

CREATE TABLE IF NOT EXISTS sync_items (
  user_id    BIGINT       NOT NULL,
  uuid       VARCHAR(64)  NOT NULL,
  type       VARCHAR(32)  NOT NULL DEFAULT 'todo',
  date       VARCHAR(10)  NOT NULL,
  data       TEXT         NOT NULL,
  deleted    TINYINT      NOT NULL DEFAULT 0,
  updated_at BIGINT       NOT NULL,
  rev        BIGINT       NOT NULL,
  PRIMARY KEY (user_id, uuid),
  CONSTRAINT uk_items_rev UNIQUE (user_id, rev)
);

-- login_logs    登录审计日志（注册/登录/登出/改密与限速拒绝，保留 90 天）
CREATE TABLE IF NOT EXISTS login_logs (
  id         BIGINT       NOT NULL AUTO_INCREMENT,
  username   VARCHAR(32)  NOT NULL DEFAULT '',
  ip         VARCHAR(45)  NOT NULL DEFAULT '',
  result     VARCHAR(32)  NOT NULL,
  created_at BIGINT       NOT NULL,
  PRIMARY KEY (id),
  INDEX idx_loginlog_user (username, created_at),
  INDEX idx_loginlog_time (created_at)
);

-- relay_jobs    手机远程派活给桌面 GAH 管家的加密中继队列（默认 24h TTL，7 天自动清理）
CREATE TABLE IF NOT EXISTS relay_jobs (
  id               VARCHAR(64) NOT NULL,
  user_id          BIGINT      NOT NULL,
  source_device_id BIGINT      NOT NULL DEFAULT 0,
  worker_device_id BIGINT      NOT NULL DEFAULT 0,
  status           VARCHAR(16) NOT NULL,
  encrypted        TINYINT     NOT NULL DEFAULT 0,
  command_payload  TEXT        NOT NULL,
  result_payload   TEXT        NOT NULL,
  error_msg        VARCHAR(512) NOT NULL DEFAULT '',
  created_at       BIGINT      NOT NULL,
  updated_at       BIGINT      NOT NULL,
  expires_at       BIGINT      NOT NULL,
  PRIMARY KEY (id),
  INDEX idx_relay_user_updated (user_id, updated_at),
  INDEX idx_relay_user_status (user_id, status, expires_at)
);
