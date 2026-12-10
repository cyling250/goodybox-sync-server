# 优化台账

> 由 /optimize 流水线维护。基线 commit：`5127e40`（2026-12-10）。
> 本次范围：仅服务端（用户参数：外部服务裁决 + 组件成熟度核查 + 完善度）。

## 基线

- 测试：34/34 全绿（mvn test，JDK 21，H2 MODE=MySQL）→ 优化后 **57/57 全绿**（+23 用例）
- 覆盖率基线（批 7 jacoco 实测）：**行 95.20%**（555/583）、instruction 95.03%、**branch 81.50%**（163/200）；行覆盖已超 75% 目标，branch 为下轮空间
- 外部服务裁决：**Redis / Nacos / MySQL 主从全部不加**——单实例两块内存 Map（限速计数器 RateLimiter.java:19、长轮询等待者 SyncService.java:61）自洽；token 走 DB 唯一索引点查；主从复制延迟会破坏"唤醒即拉"语义。扩容迁移点即上述两处
- 组件核查：HikariCP / spring-security-crypto+BouncyCastle(scrypt) / DeferredResult 长轮询 / Bean Validation / Jackson——全成熟组件，自研仅胶水层，不换

## 批次

| 批 | 内容 | 状态 |
|---|---|---|
| 1 | TLS 接线（P1 安全）：server.ssl env 接线 + BC 自签证书 HTTPS 集成测试 + deploy.md 补 TLS_ENABLED | ✅ 通过（35/35 全绿，真握手精确信任，验收代理确认无信任放松） |
| 2 | rev 并发正确性（P1）：FOR UPDATE 取号 + UNIQUE(user_id,rev) + DuplicateKey→400 + 并发测试 | ✅ 通过（38/38 全绿 + 并发套件三轮无摆动；两段式锁定读取号，探针实证 MyBatis 缓存穿透必要） |
| 3 | 长轮询竞态（P2）：3 竞态测试 + afterCommit 唤醒 + wakeWaiters 遍历修复 | ✅ 通过（41/41 全绿 + 竞态测试三连绿；唤醒移提交后、clear 删除、ISE 防御） |
| 4 | common 横切（P2/P3）：限速 Map 惰性清理 + RateLimiterTest + chunked 413 修复与测试 + 500 分支测试 | ✅ 通过（48/48 全绿 + 加测三轮无摆动；chunked 改 Filter 层计数+缓冲回放，门口方案与验收标准互斥已裁决） |
| 5 | 测试补强（P3）：注册关闭真测 + 失真注释修正 + toDto 兜底/未知字段测试 + 3 输入边界测试 | ✅ 通过（56/56 全绿；生产代码 sha1 逐字节零改动取证） |
| 6 | 代码卫生（P4）：删 constantTimeEquals + protocol.md §1 措辞 + AuthInterceptor 静态 Pattern/注入 ObjectMapper + 删死配置 | ✅ 通过（56/56 全绿；零行为变化逐 diff 行论证；含授权补改类头 javadoc） |
| 7 | 运维与文档（P3/P4）：actuator health + jacoco 报告 + env 占位符 + deploy.md 配置清单/apt 包名 | ✅ 通过（57/57 全绿三轮取证；actuator 只暴露 health 实证；覆盖率复核偏差 0%） |

**总结：7/7 批全部验收通过，零回滚、零返工**（批 6 含一次主代理授权的注释补改，非验收失败返工）。全部成果未提交（基线 5127e40），待用户提交。

## 已否决（主审过滤，防过度设计）

- push 循环 N+1 批量化：个人规模无感，明确不动
- 三个 Filter JSON 错误响应统一 helper：2 行级重复，不值得抽象
- Bucket4j / Spring Security 全家桶 / JWT：与需求不成比例，手写拦截器+查表（即时吊销）保留
- SyncItemDO @TableId WARN：复合主键设计使然，忽略

## 待续入口

- **T-134/T-135 已完成（2026-12-10）**：T-134 落地设计文档批 A1/B1（401 契约 v1.2 + 登录日志，测试 57→65）；T-135 砍除 push 域（产品裁定 APP 未立项，protocol v1.3 端点 10→9，测试 63）。桌面端批 A2/B2 由桌面仓 T-134 承载（401 弹窗/探针/退避，domain_tests 147）
- **设计文档遗留批 C/观察项**：改密失败 401 不收口（桌面端既有行为，观察项待用户裁决）；同 IP 连续登录失败叠加限速（可选增强，未排期）；4 处"协议 v1.1 §4.5"钉定注释可顺手改 §4.4
- **下次 `/optimize 测试` 续接**：branch 覆盖 81.5% 是主空间——为 jacoco 设 check 门槛（common/* 与 sync/SyncService branch ≥85%）并补弱覆盖模块；行覆盖 95.2% 已达标
- **用户侧待办**：生产 443 若此前按旧手册部署（明文 HTTP），按新 deploy.md 设 TLS 三变量重新部署；存量库执行迁移 SQL（uk_items_rev + login_logs 建表）
- 未立项观察项：application-local.yml 的 GOODYBOX_SYNC_LOG_DIR 占位符未入 deploy.md（本地 profile 开发用，影响低）
