# 部署手册（腾讯云 CVM · Ubuntu 22.04 · M1 上机时照此执行并演练）

> 目标形态：`/opt/goodybox-sync/`（代码 + data/ + logs/ 分离），systemd 守护，
> 443 直出 TLS（自建 CA），每日快照备份。升级 = `git pull && systemctl restart`。

## 1. 准备

```bash
# Node 24 LTS（gah 同版本要求；若系统源无 24 用 NodeSource）
apt install -y nodejs
node --version   # ≥ 24
# 时区与用户一致（到期扫描按服务器本地时区解释 date/time）
timedatectl set-timezone Asia/Shanghai
# 安全组放行 443/tcp（腾讯云控制台）
```

## 2. 代码与配置

```bash
mkdir -p /opt/goodybox-sync && cd /opt/goodybox-sync
git clone <server 仓库私有地址> .
npm install   # 仅 devDependencies 需要 TypeScript/vitest 的开发机；生产可直接跑（原生 TS）
```

环境变量经 systemd unit 注入（凭据不入仓）：

| 变量 | 说明 |
|---|---|
| `GOODYBOX_SYNC_PORT=443` | 监听端口 |
| `GOODYBOX_SYNC_DATA_DIR=/opt/goodybox-sync/data` | SQLite 主库与 backup/ |
| `GOODYBOX_SYNC_LOG_DIR=/opt/goodybox-sync/logs` | 结构化日志 |
| `GOODYBOX_SYNC_INVITE=<邀请码>` | 注册邀请码（逗号分隔多个；空 = 注册关闭） |
| `GOODYBOX_SYNC_TLS_CERT=/opt/goodybox-sync/certs/server.crt` | 服务器证书 |
| `GOODYBOX_SYNC_TLS_KEY=/opt/goodybox-sync/certs/server.key` | 服务器私钥 |
| `GOODYBOX_SYNC_BACKUP_KEEP_DAYS=14` | 快照保留天数 |

证书：`bash scripts/gen-cert.sh <服务器公网IP>` → `certs/ca.crt` 钉进两端客户端
（桌面设置页「CA 证书」指到该文件；移动端 network security config）。

## 3. systemd

`/etc/systemd/system/goodybox-sync.service`：

```ini
[Unit]
Description=GoodyBox Sync Server
After=network.target

[Service]
WorkingDirectory=/opt/goodybox-sync
Environment=GOODYBOX_SYNC_PORT=443
Environment=GOODYBOX_SYNC_DATA_DIR=/opt/goodybox-sync/data
Environment=GOODYBOX_SYNC_LOG_DIR=/opt/goodybox-sync/logs
Environment=GOODYBOX_SYNC_INVITE=<邀请码>
Environment=GOODYBOX_SYNC_TLS_CERT=/opt/goodybox-sync/certs/server.crt
Environment=GOODYBOX_SYNC_TLS_KEY=/opt/goodybox-sync/certs/server.key
ExecStart=/usr/bin/node src/main.ts
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
```

```bash
systemctl daemon-reload && systemctl enable --now goodybox-sync
curl -k https://127.0.0.1/api/v1/health   # {"ok":true}
```

## 4. 备份与恢复（恢复流程 M1 上机演练一次）

- 自动：服务内置每日定时 `VACUUM INTO` 快照到 `data/backup/`，保留 14 天。
- CRON 兜底（可选双保险）：`30 3 * * * /opt/goodybox-sync/scripts/backup.sh`。
- **恢复**：`systemctl stop goodybox-sync` → 用最近快照覆盖
  `data/goodybox-sync.db`（连带删 `-wal`/`-shm`）→ `systemctl start goodybox-sync`
  → 客户端下轮对账自愈（游标归零重拉 + 本地 diff 重推）。

## 5. 验收清单（M1）

- [ ] 注册/登录/改密/登出/设备列表/吊销全流程（curl 或桌面端）
- [ ] 桌面端推拉闭环（对拍脚本模拟第二客户端）
- [ ] 限速 429 / 坏 JSON 400 / 坏 token 401 就位
- [ ] 快照文件存在且可打开；手动演练一次恢复
- [ ] `journalctl -u goodybox-sync` 日志无密码/token 痕迹
