# goodybox-sync-server

GoodyBox 待办云端同步 · 服务端（**Java 21 + Spring Boot 3 + MyBatis-Plus + 腾讯云 MySQL**，
T-132 起自 Node 版迁移；架构范式参考 yudao-boot-mini 分层——controller → service(BO) →
dal(DO/Mapper) → dto，仅取分层约定，不引入其登录/租户/Redis 体系）。云上是数据主库。

[![License](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

- **功能范围（一期）**：个人账号体系（注册[邀请码]/登录/改密/设备管理）、待办同步 API
  （游标增量拉 + 幂等批量推 + 删除墓碑 + LWW + 时钟收编）、**长轮询变更唤醒
  （/sync/wait，A 机变更秒级传导 B 机）**、
  TLS 直出（自建 CA）、数据面 TencentDB MySQL（托管自动备份）
- **状态**：M1 本地完成（2026-12-09）——SpringBoot 集成测试 **34/34 全绿**（H2 MODE=MySQL）
  + 腾讯云 MySQL 连通实证；对外协议 wire 格式与 Node 版完全一致（桌面/移动端零改动）
- **需求真源**：桌面仓 `desktop/requirements/20261209-todo-cloud-sync-prd.md` §5/§8
- **协议真源**：[docs/protocol.md](docs/protocol.md)（v1.3：移除推送 token 注册端点；v1.2：401 文案契约统一；v1.1：/sync/wait + 首同步以服务端为准）
- **分支口径**：master；Node 版实现留档于历史提交（协议语义参照）

## 构建与测试（本机 JDK 21 + Maven）

```bash
mvn test          # 34 用例：auth/devices/sync/http+长轮询/墓碑清扫（H2 内存库，MODE=MySQL）
mvn package       # 产出 target/goodybox-sync-server-0.2.0.jar（可执行 fat jar）
```

## 本地运行

```bash
# 默认 profile=local：H2 文件库 ./data/sync-h2
GOODYBOX_SYNC_PORT=8080 GOODYBOX_SYNC_INVITE=<邀请码> mvn spring-boot:run

# 生产形态（腾讯云 MySQL，凭据环境变量注入不入仓）
SPRING_PROFILES_ACTIVE=prod GOODYBOX_SYNC_MYSQL_HOST=<host> \
GOODYBOX_SYNC_MYSQL_USER=<user> GOODYBOX_SYNC_MYSQL_PASSWORD=<pass> \
GOODYBOX_SYNC_PORT=443 GOODYBOX_SYNC_INVITE=<邀请码> \
java -jar target/goodybox-sync-server-0.2.0.jar
```

TLS：`GOODYBOX_SYNC_TLS_CERT/KEY` 齐备时以 https 直出（证书见 `scripts/gen-cert.sh`）；
缺省 http 仅限本地开发。部署全流程见 [docs/deploy.md](docs/deploy.md)。

## 目录

```
src/main/java/com/goodybox/sync/
  common/     ApiException/全局异常收口/Bearer 拦截器/限速与写体过滤器
  auth/       Credentials(scrypt+token 哈希)/AuthService/AuthController
  sync/       SyncService(LWW/游标/时钟收编/长轮询唤醒/墓碑清扫)/SyncController
  dal/        DO（users/devices/sync_items）+ MyBatis-Plus Mapper
  config/     AppProperties/WebMvc/拦截器装配
src/main/resources/  application.yml（公共）+ local(H2)/prod(MySQL) profile + schema.sql
src/test/      34 用例（随机端口 + H2，语义移植自 Node 版 vitest 套件）
docs/          protocol.md（协议唯一真源）/ deploy.md（CVM 上机手册）
scripts/       gen-cert.sh（自建 CA 签服务器证书）
```

## License

本项目采用 [GNU General Public License v3.0（GPL-3.0）](LICENSE)授权：任何二次开发、分发的衍生作品都必须以 GPL-3.0 开源，闭源商用不被允许。
