# goodybox-sync-server

GoodyBox 待办云端同步 · 服务端。自托管于用户腾讯云 CVM（Ubuntu 22.04），云上是数据主库。

- **技术栈**：Node 24 + TypeScript（原生跑 TS，无编译步骤）+ node:sqlite；技术形态对齐 GoodyBox 桌面仓的 `gah/` 侧车（node:http / node:crypto scrypt，零外部运行时依赖，vitest）
- **功能范围（一期）**：个人账号体系（注册[邀请码]/登录/改密/设备管理）、待办同步 API（游标增量拉 + 幂等批量推 + 删除墓碑 + LWW + 时钟收编）、荣耀推送兜底（token 注册 + 每分钟到期扫描，发送通道 M4 接）、TLS 直出（自建 CA）、SQLite 每日快照备份（VACUUM INTO，保留 14 天）
- **状态**：**M1 本地开发完成（2026-12-09，T-131）**——全部接口落地 + vitest 41 用例全绿 + 真实例双客户端对拍冒烟 13 项全过；待 CVM 上机部署（见 [docs/deploy.md](docs/deploy.md)，含恢复演练清单）
- **需求真源**：桌面仓 [../desktop/requirements/20261209-todo-cloud-sync-prd.md](../desktop/requirements/20261209-todo-cloud-sync-prd.md) §5（服务端）、§8（数据契约）
- **协议真源**：[docs/protocol.md](docs/protocol.md)（三端实现一律以此为准）
- **分支口径**：master

## 本地运行与测试（Windows / 任意有 Node ≥24 的机器）

```bash
npm install          # 仅 devDependencies（typescript / vitest / @types/node）

npm test             # vitest 41 用例：auth/devices/sync/http/backup/push 六文件逐接口
npm run typecheck    # tsc --noEmit

# 起服务（默认 http://127.0.0.1:8080，本地开发形态）
GOODYBOX_SYNC_PORT=8080 GOODYBOX_SYNC_INVITE=<邀请码> GOODYBOX_SYNC_DATA_DIR=./data node src/main.ts
```

环境变量全表见 [docs/deploy.md](docs/deploy.md) §2；`GOODYBOX_SYNC_TLS_CERT/KEY` 齐备时 node:https 直出，缺省 http 仅限本地开发。

## 目录

```
src/
  main.ts        # 入口：配置→库→路由装配→监听→三周期任务（清扫/备份/推送扫描）
  config.ts      # 环境变量唯一来源（凭据零硬编码）
  db.ts          # node:sqlite schema（users/devices/items/push_tokens/meta）+ rev 取号
  httpd.ts       # HTTP 骨架：路由表/JSON 收口/1MB 上限/Bearer 鉴权/错误契约
  auth.ts        # scrypt/token 哈希/限速纯函数 + 账号与设备路由
  sync.ts        # pull/push（LWW/游标/时钟收编）+ 墓碑清扫
  push.ts        # push/register + 每分钟到期扫描（sender M4 接荣耀 REST）
  backup.ts      # VACUUM INTO 快照 + 保留期轮换
docs/protocol.md # ★ 同步协议唯一真源（端点、字段、语义、示例）
docs/deploy.md   # 部署手册（CVM 上机步骤 + 恢复演练清单）
scripts/gen-cert.sh  # 自建 CA（10 年）签服务器证书（1 年，CN/SAN=服务器 IP）
scripts/backup.sh    # CRON 备份兜底
test/            # vitest：接口逐个测试（每用例独立实例+临时库）
```

## 双客户端对拍（模拟桌面 + 手机）

```bash
node ../desktop/temp_scripts/script_20261209_smoke_sync_server.mjs
# 13 项 PASS：注册/登录/推拉增量/LWW 拒旧/设备吊销/改密换 token 全链
```
