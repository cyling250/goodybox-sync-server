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
- 未立项观察项：application-local.yml 的 GOODYBOX_SYNC_LOG_DIR 占位符未入 deploy.md（本地 profile 开发用，影响低）——**已收口（2026-12-14 S3）**：deploy.md §7 附录已收录

## 运行记录 2026-12-14（三应用优化·服务端批，基线 `c32bdfa`）

> 结算注记：上节"全部成果未提交（基线 5127e40）"已过时——T-134 起分批入库（见 git log 至 c32bdfa），本运行（S1-S3）成果同待用户提交。

| 批 | 内容 | 状态 |
|---|---|---|
| S1 | 限速绕过封堵（P1 安全）：Filter 路由匹配改"逐段剥分号参数→一次 URL 解码"口径与 PathPatternParser 对齐，编码（l%6Fgin）/分号（login;x=1）变体同计速 + 编码变体测试 ×2；prod TLS 静默明文 WARN（ProdTlsWarn，ApplicationReadyEvent）；RateLimiter compute 原子化；wait 挂单二次复查（读 baseline 与挂单之间错过唤醒的窗口闭合） | ✅ 69/69 全绿；竞态三件套 3 轮无摆动；验收确认 fail-closed（畸形/双编码落 404） |
| S2 | branch 补弱 + jacoco check 门槛：AuthServiceTest 直调（null 四件套/非 Web currentIp/删行兜底/显式 null）、SyncServiceNormalizeTest（null 族/65 字符/超长/type 短路/clampUpdatedAt）、LoginLogService 直调（32 边界）、GlobalExceptionHandler null 兜底、负 cursor 400、BodyLimit 无长度头 GET/PUT、501 条批与 toDto 兜底；jacoco check 绑 verify（BUNDLE LINE≥0.92、auth/common 包与 SyncService BRANCH≥0.85）；§4.4 注释收口 4 处；竞态测试 hanging.get 2s→5s | ✅ 93/93 全绿；四门槛全过无放宽（common 余量 1.2pp） |
| S3 | 文档收口：protocol §8 实现边界备忘（pull limit 500/单批 500/密码≥6/405/注册关闭 403，逐条对码）+ §1 补 405 + §2 补注册关闭 + 端点计数口径（10 路由=9 业务+health）；README TLS 补 ENABLED 前提；deploy §7 附录（LOG_DIR 仅 local profile、反代 XFF 提示）；.gitignore 补 temp_scripts/ | ✅ 30+/5- 全核对；史实段落零改动 |

**总结：3/3 批验收通过，零回滚、零返工。** 测试 63→**93**（+30）；branch 汇总 79.9%→**92.2%**（auth 98.1%、common 86.2%、sync 92.0%、SyncService 92.7%、LoginLogService 与 GlobalExceptionHandler 100%）；BUNDLE LINE 95.9%。

- 本轮新增否决：password ≤128 上限（限速封堵后收益边际，可选增强待用户）；username collation 显式声明（需腾讯云实测生产 collation 再定，待用户）
- 上轮否决沿用：push N+1 批量化 / Filter JSON helper / Bucket4j / Spring Security 全家桶 / JWT / @TableId WARN
- **下次续接入口**：①jacoco 门槛余量——common 包仅 1.2pp，触碰 common 包新增分支须同步补测，否则 verify 即红（门槛的预期行为）②慢 CI：LongPollRaceTest 已放宽 5s，仍摆动再降轮次③protocol `&type=` 扩展留二期④用户侧：prod 不设 GOODYBOX_SYNC_TLS_ENABLED 启动将见 WARN（引导设三变量）；存量库迁移 SQL 同上节
