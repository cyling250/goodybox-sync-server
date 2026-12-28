# 部署手册（腾讯云 CVM · Ubuntu 22.04 · Java 21 + 腾讯云 MySQL）

> 目标形态：`/opt/goodybox-sync/`（jar + 配置分离），systemd 守护，443 直出 TLS
>（自建 CA），数据落腾讯云 MySQL（TencentDB，托管自动备份）。升级 =
> 替换 jar + `systemctl restart`。

## 1. 准备

```bash
# Java 21（openjdk-21-jre 走 Ubuntu 22.04 默认源；temurin-21-jre 默认源无此包名）
apt install -y openjdk-21-jre
# 备选 Temurin：需先加 Adoptium APT 源——
# wget -qO- https://packages.adoptium.net/artifactory/api/gpg/key/public | gpg --dearmor -o /etc/apt/trusted.gpg.d/adoptium.gpg && echo "deb https://packages.adoptium.net/artifactory/deb jammy main" > /etc/apt/sources.list.d/adoptium.list && apt update && apt install -y temurin-21-jre
java -version                    # ≥ 21
# 时区与用户一致
timedatectl set-timezone Asia/Shanghai
# 安全组放行 443/tcp（对公网）；CVM ↔ TencentDB 内网互通（同 VPC/安全组）
```

## 2. 数据库（TencentDB MySQL）

- 实例内为同步服务建独立库（表自动创建，`createDatabaseIfNotExist=true`）：
  `goodybox_sync`（users / devices / sync_items / login_logs 四表，见 `schema.sql`）。
- 建专用账号并授权（勿复用高权限账号）：
  ```sql
  CREATE DATABASE IF NOT EXISTS goodybox_sync DEFAULT CHARSET utf8mb4;
  CREATE USER 'goodybox'@'%' IDENTIFIED BY '<强密码>';
  GRANT ALL PRIVILEGES ON goodybox_sync.* TO 'goodybox'@'%';
  ```
- 备份策略走 TencentDB 控制台的自动备份（无需服务端另做快照）。
- 存量库升级（rev 唯一约束兜底取号竞态）：执行
  `ALTER TABLE sync_items DROP INDEX idx_items_rev, ADD CONSTRAINT uk_items_rev UNIQUE (user_id, rev);`
  （全新部署走新 schema.sql 自动带唯一约束，无需此步。）
- 存量库升级（登录审计表）：执行
  `CREATE TABLE IF NOT EXISTS login_logs (id BIGINT NOT NULL AUTO_INCREMENT, username VARCHAR(32) NOT NULL DEFAULT '', ip VARCHAR(45) NOT NULL DEFAULT '', result VARCHAR(32) NOT NULL, created_at BIGINT NOT NULL, PRIMARY KEY (id), INDEX idx_loginlog_user (username, created_at), INDEX idx_loginlog_time (created_at));`
  （与 schema.sql 同文，幂等可重复执行；全新部署走新 schema.sql 自动带表，无需此步。
  生产 sql init 每次启动执行 schema.sql 且全为 `IF NOT EXISTS`，重启服务即自动补建，手工执行仅为预建。
  登录日志保留 90 天为服务端常量，自动清扫，无新增环境变量。）
- 存量库清理（推送 token 预留表下线，产品裁定移动端推送方案未立项、不留预留）：执行
  `DROP TABLE IF EXISTS push_tokens;`
  （幂等可重复执行；全新部署无此表，无需此步。）

## 3. 代码与 TLS

```bash
mkdir -p /opt/goodybox-sync && cd /opt/goodybox-sync
# 构建机（Windows/任意 JDK21+Maven）：mvn -q package 产出 target/goodybox-sync-server-*.jar
# 上传 jar 到 /opt/goodybox-sync/
bash scripts/gen-cert.sh <服务器公网IP>   # 产出 certs/ca.crt 与 server.{crt,key}
# ca.crt 钉进两端客户端（桌面设置页 CA 路径 / 移动端 network security config）
```

## 4. systemd

`/etc/systemd/system/goodybox-sync.service`（凭据经 Environment 注入，不入仓）：

```ini
[Unit]
Description=GoodyBox Sync Server (Java)
After=network.target

[Service]
WorkingDirectory=/opt/goodybox-sync
Environment=GOODYBOX_SYNC_PORT=443
Environment=GOODYBOX_SYNC_INVITE=<邀请码>
# TLS 开关：true 时按 CERT/KEY 以 https 直出；缺省 false 明文 HTTP
Environment=GOODYBOX_SYNC_TLS_ENABLED=true
Environment=GOODYBOX_SYNC_TLS_CERT=/opt/goodybox-sync/certs/server.crt
Environment=GOODYBOX_SYNC_TLS_KEY=/opt/goodybox-sync/certs/server.key
# 墓碑保留天数（到期物理清除；缺省 90）
Environment=GOODYBOX_SYNC_TOMBSTONE_KEEP_DAYS=90
# /auth/* 限速：每 IP 每分钟（缺省 10）
Environment=GOODYBOX_SYNC_AUTH_RATE_LIMIT=10
# 长轮询挂起时长毫秒（缺省 25000）
Environment=GOODYBOX_SYNC_LONG_POLL_TIMEOUT_MS=25000
Environment=SPRING_PROFILES_ACTIVE=prod
Environment=GOODYBOX_SYNC_MYSQL_HOST=<TencentDB 内网地址>
Environment=GOODYBOX_SYNC_MYSQL_PORT=3306
Environment=GOODYBOX_SYNC_MYSQL_DB=goodybox_sync
Environment=GOODYBOX_SYNC_MYSQL_USER=goodybox
Environment=GOODYBOX_SYNC_MYSQL_PASSWORD=<强密码>
ExecStart=/usr/bin/java -jar /opt/goodybox-sync/goodybox-sync-server-0.2.0.jar
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
```

```bash
systemctl daemon-reload && systemctl enable --now goodybox-sync
curl -k https://127.0.0.1/api/v1/health   # {"ok":true}
```

健康判据：`GET /actuator/health`（actuator，含 DB 连通探针；只暴露 health 端点）
返回 `{"status":"UP"}`，systemd/巡检可用其替代静态 `/api/v1/health`。

## 5. 部署约束（单实例）

**一期必须单实例部署**：一台 CVM + 一个 systemd 服务承载全部流量，不扩多实例、前面不加
负载均衡、不做双跑（blue-green 同时在线）。原因是服务端有两处状态在进程内，跨进程不共享：

- **长轮询唤醒**：`/sync/wait` 的挂单存在进程内 `ConcurrentHashMap`（`SyncService` 的
  `waiters` 字段，按账号挂 `DeferredResult`），push 提交后只唤醒**本进程**的等待者。
  多实例下客户端挂在 A、push 落到 B，A 的挂单收不到唤醒，只能干等到超时——表现为
  "秒级唤醒失效、退化成 25 秒一轮轮询"（数据不丢，是体验劣化）。
- **rev 取号**：`sync_items.rev` 的账号级单调递增靠进程内行锁串行化（事务内
  `FOR UPDATE` 读取号 + `UNIQUE(user_id, rev)` 兜底）。两个实例各自取号会撞号或跳号：
  撞号被唯一约束拒绝（对端收 400），跳号让 pull 游标越过尚未提交的更低 rev 行——
  **rev 单调性被破坏、游标语义失效，可能漏读变更**（比唤醒丢失更严重）。

所以扩容不是"再加一台机器"，而是先把这两处状态外置，前置条件缺一不可：

1. **Redis pub/sub 唤醒**：push 提交后发布账号级消息，各实例订阅并唤醒本进程 waiter；
2. **数据库序列取号**：rev 改由数据库序列/号段分配（如序列表或 `AUTO_INCREMENT` 辅助表），
   替代进程内行锁串行。

两个前置条件都落地并验证通过之前，禁止多实例（含容器多副本、systemd 起多份、反向代理后
挂多台）。一期也没有负载均衡需求：健康判据仍用 `GET /actuator/health` 单点巡检即可。

## 6. 备份与恢复

- 数据面：TencentDB 自动备份（控制台配置保留期）+ 可选手动 `mysqldump`。
- **恢复**：TencentDB 控制台按备份点回档（或 mysqldump 导回）→ 客户端下轮对账
  自愈（游标归零重拉 + 本地 diff 重推；无基线条目以服务端为准收编）。

## 7. 验收清单（M1 上机）

- [ ] 注册/登录/改密/登出/设备列表/吊销全流程
- [ ] 桌面端推拉闭环 + 长轮询秒级唤醒（对拍脚本模拟第二客户端）
- [ ] 限速 429 / 坏 JSON 400 / 坏 token 401 / 超限 413 就位
- [ ] TencentDB 自动备份开启；回档演练一次
- [ ] `journalctl -u goodybox-sync` 日志无密码/token 痕迹

## 8. 附录

- 本地开发变量 `GOODYBOX_SYNC_LOG_DIR`：仅 local profile（application-local.yml）的
  服务端日志目录，缺省 `data/logs`；不进 systemd 生产配置（生产日志走 journalctl）。
- 引入反向代理（nginx 等）前，先处理 X-Forwarded-For 与限速取 IP 口径：服务端限速
  按 `remoteAddr` 取源 IP，不透传真实客户端 IP 则限速按代理 IP 计。
