# 项目交接文档（goodybox-sync-server）
> 本文档由 AI 维护，用于任务交接。主档 ≤ 500 行，旧条目见 docs/handover/archive/（暂无）。
> 最后更新：2026-12-14 19:5x · Agent_20261214120000

## 项目快照
- 维护智能体：Agent_20261214120000
- GoodyBox 待办云同步服务端：Java 21 + Spring Boot 3.3.4 + MyBatis-Plus 3.5.7，yudao-mini 分层（controller/service/dal/dto）；存储生产腾讯云 MySQL、本地/测试 H2 MODE=MySQL。
- 业务域：auth（注册/登录/设备/改密，scrypt + token SHA-256 哈希查库）+ sync（pull/push LWW、长轮询 /sync/wait、墓碑 90 天清扫）+ 登录审计（login_logs 表，四端点+限速埋点，REQUIRES_NEW 独立事务，90 天清扫）。**push 域已整体砍除**（T-135 产品裁定：APP 未立项不留预留，移动端常驻后台无服务端推送场景；协议 v1.3 端点 10→9）。协议唯一契约：docs/protocol.md v1.3（401=登录已失效，请重新登录——客户端收到即终止同步会话并要求重登；登录失败同走 401 文案独立防枚举）。
- 数据库四表：users / devices / sync_items（UNIQUE(user_id,rev) 取号兜底）/ login_logs（登录审计）。
- 部署：systemd 单机（docs/deploy.md），TLS 可选直出（GOODYBOX_SYNC_TLS_ENABLED/CERT/KEY，缺省明文）；外部依赖仅 MySQL——Redis/Nacos/主从均经裁决不加（详见 docs/optimization/ledger.md 基线节）。
- 常用命令：`mvn verify`（93 用例 + jacoco 报告与 check 门槛，报告在 target/site/jacoco/）；JDK 21 切换前缀 `JAVA_HOME="D:\JAVA\jdk21" PATH="/d/JAVA/jdk21/bin:$PATH"`；依赖已缓存，下载走代理 http://127.0.0.1:17890。
- 红线：不改 protocol.md wire 语义（含 §8 实现边界备忘五条口径）；生产凭据只走环境变量不入仓；jacoco check 门槛已设（BUNDLE LINE≥92%，auth/common 包与 SyncService BRANCH≥85%）——verify 红了先补测试，不许降门槛。

## 历史任务
- 维护智能体：Agent_20261214120000

### T-138 三应用优化（/optimize）服务端批：限速绕过封堵＋branch 补弱＋jacoco 门槛＋文档收口
- 执行智能体：Agent_20261214120000
- 结果：✅ S1-S3 三批全过零回滚——限速 Filter 解码口径修复封堵爆破绕过（编码/分号变体同计）、prod TLS 静默明文 WARN、RateLimiter 原子化、长轮询挂单二次复查；测试 63→93、branch 79.9%→92.2%（jacoco check 四门槛落地）；protocol §8 边界备忘/README TLS 前提/deploy 附录
- 相关坑：无新增 ｜ 台账：[docs/optimization/ledger.md](optimization/ledger.md)

### T-137 开源推送——README 公开化清理
- 执行智能体：Agent_20261212213900
- 结果：✅ README 清理开发痕迹（内部任务号/Node 版迁移史/内部 PRD 链接/分支口径 → 姊妹仓库 GitHub 链接；测试数 34 过时校准为 60+，实测 @Test 64）并随 LICENSE 提交推送上库
- 相关坑：无新增

### T-136 开源准备——LICENSE 补齐与敏感信息浅扫
- 执行智能体：Agent_20261212213900
- 结果：✅ 补 GPL-3.0 LICENSE（与桌面仓同版原文，md5 三仓一致）+ README License 章节/badge（版权归属句 cyling250）；敏感信息浅扫零硬编码凭据/无密钥文件入库
- 相关坑：无新增

### T-135 砍除 push 域（产品裁定：APP 未立项不留预留）
- 执行智能体：Agent_20261210110000
- 结果：✅ PushController/PushTokenDO/PushTokenMapper 三文件删除 + schema push_tokens 表删除 + protocol.md v1.2→v1.3（删 §4.4，端点 10→9，原 §4.5 顺延）+ 2 个 push 测试用例删除 + chunked 用例改道 sync/push + deploy.md 存量库 DROP 迁移；grep 全仓 push 域零残留；测试 65→63 全绿
- 相关坑：无新增 ｜ 观察项：4 处"协议 v1.1 §4.5"版本钉定注释（历史引用如实，后续触碰 sync 域时可顺手改 §4.4）

### T-134 服务端完善落地（401 契约 v1.2 + 登录日志）
- 执行智能体：Agent_20261210110000
- 结果：✅ 按设计决策文档（F:\GoodyBox\docs\design\GoodyBox待加入设计.md）批 A1/B1 落地：401 文案统一"登录已失效，请重新登录"（ErrorMessages 六常量收敛全仓散落字面量，protocol.md v1.1→v1.2 增补 401 客户端语义契约）；login_logs 登录审计表 + 注册/登录/登出/改密/限速五处旁路埋点（REQUIRES_NEW 独立事务防回滚丢行）+ 90 天清扫挂既有调度；测试 57→65 全绿两轮
- 相关坑：无新增 ｜ 设计依据：F:\GoodyBox\docs\design\GoodyBox待加入设计.md（yudao 学习产物的 GoodyBox 采纳决策，含五项点名设计与取舍清单）

### T-133 服务端全面优化（/optimize：外部服务裁决+组件核查+7 批修复）
- 执行智能体：Agent_20261210110000
- 结果：✅ 7 批全部验收通过零回滚；测试 34→57 全绿；TLS 接线补全（P1）、rev 并发取号修复（P1）、长轮询竞态/限速清理/chunked 413（P2）、actuator+jacoco（行覆盖基线 95.2%，branch 81.5%）；Redis/Nacos/主从裁决不加。
- 相关坑：P-001~P-004 ｜ 细档：[docs/optimization/ledger.md](optimization/ledger.md)（批次明细/验收证据/否决项）
- 更早任务：T-131/T-132 见 git log（5127e40、bcb9cb8），无 handover 条目。

## 当前任务
- 维护智能体：Agent_20261214120000

（无——占位）

## 踩坑记录
- 维护智能体：Agent_20261214120000

### P-002 本地 H2 在线检查漏带 AUTO_SERVER 参数会杀掉 server 进程
- 关联任务：T-135 ｜ 记录智能体：Agent_20261210110000
- 现象：server 运行中用 H2 Shell 连 `data/sync-h2` 执行 DROP（连接串漏了 AUTO_SERVER=TRUE），随后 server 进程无异常栈、无优雅关闭日志地死亡（外部硬杀特征）。
- 原因：application-local.yml 库 URL 带 AUTO_SERVER=TRUE（server 为持有方）；不带该参数的外部连接会以嵌入式方式接管文件锁，与持有方冲突致其被终止。
- 解决：重启即恢复。教训：server 运行期间在线查库，连接串必须与 server 同参（含 `AUTO_SERVER=TRUE`）；执行 DROP 等写操作前先停 server 或确认参数齐全。

### P-001 TestRestTemplate 会替换自定义请求工厂
- 关联任务：T-133 ｜ 记录智能体：Agent_20261210110000
- 现象：自建 SSLContext 的 HttpComponents 工厂被 TestRestTemplate 静默替换回 JVM 默认信任库，自签证书握手必败。
- 原因：TestRestTemplate(RestTemplateBuilder) 构造器对 HttpComponentsClientHttpRequestFactory 类型恒强制换默认实例。
- 解决：用非 HttpComponents 类型的透传包装工厂（见 TlsApiTest 注释）。教训：TestRestTemplate 定制信任链必须隔掉工厂替换路径。

### P-004 MyBatis 一级缓存吃掉同事务锁定读
- 关联任务：T-133 ｜ 记录智能体：Agent_20261210110000
- 现象：两段式 FOR UPDATE 取号第二发命中会话本地缓存返回旧顶行，并发 push 仍撞号。
- 原因：MyBatis 默认一级缓存对同事务同语句命中，锁定读退化为旧快照；H2 另拒绝聚合+FOR UPDATE。
- 解决：lockTopRev 加 `@Options(useCache=false, flushCache=TRUE)` 强制穿透（SyncItemMapper）。教训：事务内"先锁后读"必须穿透一级缓存，MySQL 生产同样必要。

### P-003 Filter 流内抛异常会被 Jackson 包装改码
- 关联任务：T-133 ｜ 记录智能体：Agent_20261210110000
- 现象：计数流超限抛 413 异常，@RequestBody 侧被包成 HttpMessageNotReadableException 落 400。
- 原因：Spring 6.1 将 body 读取的 RuntimeException 也统一包装，@RestControllerAdvice 拿不到原始码。
- 解决：计数前置到 Filter 层就地完成，超限直接写 413，异常不过 Jackson（BodyLimitFilter）。教训：状态码契约敏感的体校验必须在 Filter 层闭环。

## 修改台账
- 维护智能体：Agent_20261214120000

- 2026-12-14 19:5x Agent_20261214120000 ｜ 全板块 ｜ 修订+新增 ｜ P-002 重号改编 P-004（T-133 引用改 P-001~P-004）、板块维护智能体行补齐、快照命令/红线刷新（93 用例+jacoco 门槛）、T-138 条目
- 2026-12-12 21:5x Agent_20261212213900 ｜ README/历史任务/台账 ｜ 公开化+新增 ｜ T-137 条目（README 清理开发痕迹 + 推送上库）
- 2026-12-12 21:40 Agent_20261212213900 ｜ 历史任务/台账 ｜ 新增 ｜ T-136 条目（开源 LICENSE + README 章节 + 敏感信息浅扫）
- 2026-12-10 13:10 Agent_20261210110000 ｜ 全板块 ｜ 初建 ｜ T-133 条目 + P-001~003 + 快照
- 2026-12-16 21:1x Agent_20261216201200 ｜ git(批次提交推送 9ff37a1 走代理) / 测试(mvn test 93 绿，jdk21+H2) ｜ 用户令「本地和远程合并…推送，提交」：T-138 服务端批入库推送（12-14 批完成未提交，今日三仓统一收尾） ｜ 编号独立于桌面仓（server T-138≠desktop T-138 CLI 化）
