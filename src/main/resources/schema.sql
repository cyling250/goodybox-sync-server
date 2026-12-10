-- ============================================================
-- GoodyBox Sync 数据库 schema（MySQL 方言，H2 MODE=MySQL 同源可用）。
-- 全部时刻列统一 BIGINT epoch 毫秒（与协议 updated_at 同口径，免时区歧义）。
-- ------------------------------------------------------------
-- users        账号（一期实际单用户，表结构按多用户设计）
-- devices      登录设备与 token（只存哈希；revoked=吊销）
-- sync_items   同步条目主表：rev 全账号单调递增（pull 游标依据，唯一约束兜底取号竞态）
-- push_tokens  荣耀推送 token 注册表（M4 消费）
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

CREATE TABLE IF NOT EXISTS push_tokens (
  user_id     BIGINT       NOT NULL,
  device_id   BIGINT       NOT NULL,
  honor_token VARCHAR(4096) NOT NULL,
  updated_at  BIGINT       NOT NULL,
  PRIMARY KEY (user_id, device_id)
);
