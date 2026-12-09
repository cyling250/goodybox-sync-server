# goodybox-sync-server

GoodyBox 待办云端同步 · 服务端。自托管于用户腾讯云 CVM（Ubuntu 22.04），云上是数据主库。

- **技术栈**：Node 24 + TypeScript（原生跑 TS，无编译步骤）+ node:sqlite；技术形态对齐 GoodyBox 桌面仓的 `gah/` 侧车（node:http / node:crypto scrypt，零外部运行时依赖，vitest）
- **功能范围（一期）**：个人账号体系（注册[邀请码]/登录/改密/设备管理）、待办同步 API（游标增量拉 + 幂等批量推 + 删除墓碑）、荣耀推送兜底调度、TLS 直出（自建 CA）、SQLite 每日快照备份
- **状态**：M0 未开工（需求已定稿，见下方需求书）
- **需求真源**：桌面仓 [../desktop/requirements/20261209-todo-cloud-sync-prd.md](../desktop/requirements/20261209-todo-cloud-sync-prd.md) §5（服务端）、§8（数据契约）
- **协议真源**：`docs/protocol.md`（M0 产出，三端实现一律以此为准）
- **分支口径**：master；首次提交前仓库为空属正常
