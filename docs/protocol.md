# GoodyBox 待办同步协议 v1.2

> 本文档是三端（goodybox-sync-server / GoodyBox 桌面 / goodybox-mobile）同步协议的**唯一真源**，
> 三端实现如有出入以本文档为准并回改实现。v1（2026-12-09）随桌面端 M2 定稿；
> v1.1（2026-12-09，T-132 服务端迁 Java）新增长轮询端点与首同步语义修订；
> v1.2（2026-12-10，T-134 批 A1 服务端）统一 401 错误文案契约并增补其客户端语义约定，
> 端点与 wire 格式零改动。
> 需求背景见桌面仓 `desktop/requirements/20261209-todo-cloud-sync-prd.md`（§5/§8）。

## 1. 总则

- 传输：HTTPS（自建 CA 签发的服务器证书，有效期 1 年，CN/SAN 必须携带服务器 IP——
  客户端按证书主机名校验）；端口 443 直用。本地联调可用 `http://` 明文。
- 编码：REST + UTF-8 JSON；请求/响应体均为 JSON 对象。
- 鉴权：登录后签发长期 token（随机 32 字节 hex），请求头携带：

  ```
  Authorization: Bearer <token>
  ```

  token 服务端只存哈希（scrypt 体系外单独 sha256），验证按哈希等值查库；吊销即时生效。
- 限速：`/auth/*` 按源 IP 限速约 10 次/分钟；其余端点个人自用不设。
- 错误统一 `{"error": "<人类可读描述>"}` + HTTP 状态码：
  `400` 参数错 ／ `401` 登录已失效 ／
  `403` 邀请码错误或旧密码错误 ／ `404` 未知端点或设备 ／ `413` 请求体超限（1MB）／
  `429` 限速 ／ `500` 内部。
  - `401` 文案固定为「登录已失效，请重新登录」——客户端收到 401 即视为登录失效：
    终止当前同步会话、提示重新登录。token 永不过期，token 校验 401 仅在 token 不存在
    （未登录/伪造）或被吊销（登出/改密/设备吊销）时返回；登录失败同走 401
    （文案「用户名或密码错误」，不区分无此用户/密码错，防枚举）。

## 2. 账号端点

| 方法与路径 | 请求体 | 成功响应 | 鉴权 |
|---|---|---|---|
| POST `/api/v1/auth/register` | `{"username","password","invite","deviceName"}` | `{"token","deviceId"}` | 无（邀请码门槛，邀请码经服务端环境变量配置） |
| POST `/api/v1/auth/login` | `{"username","password","deviceName"}` | `{"token","deviceId"}` | 无 |
| POST `/api/v1/auth/logout` | `{}` | `{"ok":true}` | token（注销当前 token = 删除当前设备记录，客户端随之清本地凭据） |
| POST `/api/v1/auth/password` | `{"oldPassword","newPassword"}` | `{"token","deviceId"}`（新 token，当前设备换发） | token（改密并吊销其他会话） |
| GET `/api/v1/devices` | — | `{"devices":[{"id","name","lastSeen"}...]}` | token（只列未吊销设备） |
| DELETE `/api/v1/devices/{id}` | — | `{"ok":true}` | token（吊销指定设备；重复吊销/他人设备/不存在 → 404） |

- `deviceName` 由客户端上报（≤64 字符，空则服务端记「未命名设备」）；同一账号重复登录产生新设备记录。
- 登录失败统一 401（不区分「无此用户/密码错」），`/auth/*` 按源 IP 限速 10 次/分钟。
- 密码哈希 scrypt（node:crypto 内置），凭据零硬编码零落日志。

## 3. 同步条目（type: todo）

```json
{
  "uuid": "1a2b3c4d",
  "type": "todo",
  "date": "2026-12-09",
  "title": "交月报",
  "desc": "",
  "text": "交月报",
  "done": false,
  "time": "14:30",
  "remindMinutes": 15,
  "deleted": false,
  "updated_at": 1765263000000
}
```

| 字段 | 类型 | 约定 |
|---|---|---|
| `uuid` | string | 条目全局 id（桌面端 8 位 hex 口径）；三端同一命名空间 |
| `type` | string | 一期恒为 `"todo"`；二期新数据类型=新 `type` 值 |
| `date` | string | `yyyy-MM-dd`；必须可解析为有效日期 |
| `title` / `desc` / `text` | string | 卡片标题／简介／正文（text 兜底展示） |
| `done` | bool | 完成态 |
| `time` | string | `HH:mm`；空 = 全天、不参与提醒 |
| `remindMinutes` | int | 提前量：`-1` 跟随全局默认 / `0` 不提醒 / `1..720` 覆盖 |
| `deleted` | bool | 删除墓碑（true = 已删除）；墓碑服务端保留 90 天后物理清除 |
| `updated_at` | int | 毫秒 epoch；LWW 依据，服务端时钟为权威 |
| `rev` | int | **仅 pull 返回**：账号级单调递增序号（游标依据）；推送时忽略 |

**桌面端不同步的字段**：`ai`（agent 自管条目不出桌面，推送前过滤、拉取侧也不落盘）、
`notified`（提醒已弹标记是设备本地态）。两端实现不得把这两个字段搬上协议。

## 4. 同步端点

### 4.1 拉取 `GET /api/v1/sync/pull?cursor=<int>&limit=<int>`

- 增量语义：返回账号级单调递增 `rev` **大于 cursor** 的变更（含墓碑），按 rev 升序。
- `limit` 服务端默认 200，客户端可传；`changes` 非空时必然伴随更大的新 cursor。
- 成功响应：

  ```json
  {"changes": [ <同步条目>... ], "cursor": 1234}
  ```

- 客户端循环拉取直到 `changes` 为空（每页应用后再拉下一页）。
- 可选扩展 `&type=todo`（一期客户端可不传，服务端按账号全量返回）。

### 4.2 推送 `POST /api/v1/sync/push`

- 请求体 `{"items": [ <同步条目（不含 rev）>... ]}`；批量幂等，按 uuid upsert。
- 应用条件：**仅当推送条目 `updated_at` 新于服务端现存记录**，否则该条丢弃并回
  `applied:false`（服务端已有更新版本）。
- 时钟偏差护栏：推送条目 `updated_at` 晚于服务器当前时间 5 分钟以上的，按服务器
  时间收编应用（防单端时钟跑偏永久压制对端）。
- 成功响应（与请求 items 一一对应）：

  ```json
  {"applied": [true, false], "cursor": 1300}
  ```

### 4.3 健康检查 `GET /api/v1/health` → `{"ok":true}`（无鉴权）

### 4.4 推送注册 `POST /api/v1/push/register`

- `{"honorToken":"..."}`（移动端上报荣耀推送 token；桌面端不调用）。鉴权 token。

### 4.5 变更唤醒（长轮询）`GET /api/v1/sync/wait?cursor=<int>`（v1.1 新增）

- 客户端在对账收尾后挂起本请求；服务端同账号任一客户端 push 落库即提前返回
  `{"cursor": <账号当前最大 rev>}`；无变更则挂起至多 25s 后超时返回同形态响应。
- 客户端对比返回 cursor 与自身游标：更大 → 立即执行一轮对账（幂等 pull）；
  相同 → 原地重挂。数据面始终走 pull，本端点只做唤醒，不携带条目。
- 客户端传输超时应大于 25s（桌面端 35s）；失败指数退避重挂（不打扰用户）。
- 语义约束：A 机删除/修改落库后，B 机的挂单即刻被唤醒——「服务端自动推给 B」
  由该通道 + B 机对账闭环实现。

## 5. 客户端合并语义（桌面/移动一致，v1.1 修订）

1. **镜像基线**：客户端本地持有「上次同步完成的条目副本」（mirror，含墓碑）与游标，
   持久化；本地检测 = 当前库与 mirror 逐条比对（内容 diff，忽略本地态字段）。
2. **本地变更（两段式，v1.1）**：
   * 有基线（uuid 在 mirror）且内容不一致/消失 → 真实本地编辑/删除 → 记 pending，
     首次检出时刻 ≈ 编辑时刻，作为 LWW 时间戳；推送时 `updated_at` 取推送时刻；
   * 无基线（uuid 不在 mirror；首登录/本地状态归零场景）→ **不判归属、不盖时间戳**，
     等拉取后定性（见 3.b）。
3. **对账次序**：检测 → 分页拉取 → 定性 → 推送。
   a. 远端条目 `updated_at` 大于 mirror 中该 uuid 的 `updated_at` 才应用；存在 pending
      且 pending 时间戳更新（本地编辑晚于远端编辑）→ 跳过应用，本地版本随后推送胜出；
   b. **无基线条目以服务端为准**：服务端存在同 uuid（内容冲突无法判新旧）→ 服务端
      版本无条件落镜像并覆盖本地副本——「A 老版本登录不得以本地为准」；服务端不存在
      → 定性为本地真新条目，记 pending 推送；
   c. 离线「先增后删」且从未上云 → 不产生任何推送（服务端无痕）；已上云条目本地删除
      → 墓碑推送传播到所有端。
4. **推送结果**：`applied:true` → 该条写入 mirror、清 pending；`applied:false` →
   保持 pending，下轮对账先拉服务端新版本（LWW：服务端版本更新时自然胜出）。
5. **应用进库**：逐条 upsert（uuid 命中即原位更新、date 变更即搬家），墓碑 = 按
   uuid 移除；绝不整表替换。

## 6. TLS 与证书

- `scripts/gen-cert.sh` 自建 CA（10 年）签发服务器证书（1 年，CN/SAN=服务器 IP）。
- 两端只钉 CA 证书（桌面：设置页指定 CA 路径或默认 `dataRoot/sync/ca.crt`；
  移动端：network security config）。换证书/换服务器无需重发客户端。
- 任何 SslError 一律失败不忽略（防降级 MITM）。

## 7. 版本

- 协议不匹配的护栏：客户端对未知 `type` 条目跳过不应用；服务端对未知字段忽略。
- v1 起字段只增不改语义；破坏性变更升 v2 并保留 v1 端点过渡期。
