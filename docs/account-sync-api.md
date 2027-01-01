# 诺眠账号 / PRO / 云同步 API（v1）

官方服务基地址：`https://nomi-reader.duckdns.org`（客户端内置，不可修改）。服务端参考实现见 `server/nomi_server.py`。

> 许可边界：客户端以 AGPL-3.0 开源；官方账号服务、云同步、支付 / 赞助（含官方收款码与专属备注码规则）、PRO 权益校验与运营后台 `/admin` 为独立闭源运营服务，本接口文档仅描述公开可达的 HTTP 契约，不构成对服务端实现的授权。

## 通用约定

- 所有 API 以 `/api/v1` 为前缀，请求 / 响应均为 UTF-8 JSON（`Content-Type: application/json; charset=utf-8`）。
- 鉴权：`Authorization: Bearer <token>`（登录 / 改邮箱 / 注销 / 设备 / 画像 / 订单 / 同步等需登录）。
- 设备头（建议所有请求携带）：`X-Device-Id`（每安装随机 ID）、`X-Device-Name`、`X-Device-Platform`、`X-Client-Version`。登录时用于设备数量限制与设备列表。
- 成功响应包含 `"ok": true`；错误统一为 `{"ok":false,"code":"...","error":"中文提示"}` + 对应 HTTP 状态码。
- 请求体上限：普通接口 64 KiB，`PUT /sync` 2 MiB，超出返回 `413 payload_too_large`。
- 错误码示例：`invalid_json`、`invalid_email`、`invalid_code`、`invalid_purpose`、`unauthorized`、`pro_required`、`device_limit`、`account_disabled`、`rate_limited`、`not_found`、`method_not_allowed`。
- **客户端网络与登录流程（v1.2.0 增量）**：客户端 `AccountStore.apiRequest` 固定携带 `Connection: close`，对传输异常（连接被重置 / TLS 握手失败 / 超时 / DNS 失败）最多自动重试 3 次（350ms / 900ms 退避，每次全新连接）：第 1 次走域名 `nomi-reader.duckdns.org`，若域名解析失败或 HTTPS 握手被重置，后续重试自动改用官方服务器静态 IP（`FALLBACK_HOST_IPS`，当前 `34.55.249.222`，可同时由公共 DoH 解析刷新）直连，并携带 `Host: nomi-reader.duckdns.org` 与按域名校验证书（服务端 Nginx 单站点默认证书即该域名证书）。底层异常分类为 `dns` / `timeout` / `tls` / `connect` / `reset` / `network` 给出可定位中文提示（已修正此前中文被写成 `?` 的编码问题）；服务端业务错误（4xx/5xx JSON 的 `code` / `error`）原样透出。验证码发送成功会弹出「验证码已发送」提醒；发送失败会弹出「验证码发送失败」弹窗并说明原因与已自动重试 / 直连。
- **设备 ID 与 3 台设备上限（v1.2.0+）**：客户端设备 ID 优先由 `ANDROID_ID + 包名` 经 MD5 派生（`a` + 23 位十六进制），同一台手机同一签名下重新安装 / 清除应用数据后仍保持不变；已有安装继续沿用本机已保存的 ID。`POST /api/v1/auth/login-code` 同时通过 `X-Device-Id`（及别名 `X-Nomi-Device-Id`）请求头与请求体 `deviceId / deviceName / platform / deviceModel` 上报设备信息，避免代理或网关过滤自定义头导致服务端无法识别同一台设备。请求体带 `"replaceOldest": true` 时，服务端在 3 台设备额度已满时**自动下线最早活跃的旧设备**并允许本次登录（不再把用户永久锁在门外）；不带该字段的旧请求仍返回 `403 device_limit`。`GET /api/v1/account/devices` 返回设备 ID 供「我的 → 登录设备」展示与手动移除。**登录弹窗**初始只提交邮箱与 6 位验证码（不提交昵称）；`POST /api/v1/auth/login-code` 的响应 `created` 字段用于客户端分流：`created=false` 已有账户直接进入应用；`created=true` 新账户会再弹出「设置昵称」步骤（`POST /api/v1/account` 修改昵称，可跳过用邮箱前缀），完成首次注册资料。
- **官网 / 帮助文档入口**：客户端「设置 → 关于诺眠 → 前往官网 / 帮助文档」统一跳转 `https://nomi-reader.duckdns.org/#faq`（官网承载完整帮助文档与 FAQ）。

## 用户对象

```json
{
  "id": "u_1a2b3c4d",
  "email": "user@example.com",
  "nickname": "听雨的人",
  "signature": "",
  "emailVerified": true,
  "createdAt": 1798500000000,
  "updatedAt": 1798500000000,
  "proActive": true,
  "proUntil": 1801092000000,
  "proPlan": "month",
  "proSource": "wechat"
}
```

- `proActive` / `proUntil` 是服务端唯一权威的 PRO 状态：`proActive = proUntil > now`（`now` 为服务器当前时间，严格大于才有效）。`proPlan` 为最近一次方案（`month` / `year` / `admin` / `redeem` 等），`proSource` 为最近一次来源（`wechat` / `sponsor_qr` / `redeem` / `admin` 等）。
- 客户端不得用设备本地时钟或本地计时器自行判定 PRO：打开会员页 / 使用 PRO 权益前向 `GET /api/v1/auth/me` 或对应受保护接口实时确认，服务端返回的 `proActive` 是唯一依据；离线或网络异常时不得把未确认状态当作已开通。

## 1. 健康检查

`GET /api/v1/health`（无需鉴权）

返回 `ok`、`service`、`devMode`、`mailConfigured`、`payConfigured`、`wechatPay`、`proPlans`、`maxDevices`。用于部署自检与客户端判断服务能力。

## 2. 邮箱验证码（仅验证码登录）

`POST /api/v1/auth/email-code`

```json
{ "email": "user@example.com", "purpose": "login" }
```

| purpose | 是否需要 Bearer | 说明 |
| --- | --- | --- |
| `login` | 否 | 登录 / 自动注册。邮箱已注册则登录；未注册则验证码通过后自动创建账号。触发每日注册上限时新邮箱返回 429。 |
| `change_email` | 是 | 绑定当前账号，`email` 填**新邮箱**（已被占用返回 409 `email_registered`）。 |
| `delete` | 是 | 绑定当前账号，`email` 必须为当前账号邮箱。 |

成功 `200 { "ok": true, "expiresIn": 600 }`。仅开发模式且未配置 SMTP 时额外返回 `devCode`。

- 验证码 6 位数字、10 分钟有效、一次性使用、最多尝试 5 次；重发会作废旧码。
- 同 `邮箱 + purpose` 60 秒冷却；每日 UTC 发送总量受 `NOMI_DAILY_CODE_LIMIT` 限制，新增注册数受 `NOMI_DAILY_SIGNUP_LIMIT` 限制。
- 邮件未配置返回 503 `mail_not_configured`，SMTP 发送失败返回 502 `mail_send_failed`。
- 旧的密码注册 / 登录 / 改密 / 重置接口已全部移除（404）。

## 3. 验证码登录 / 自动注册

`POST /api/v1/auth/login-code`

```json
{ "email": "user@example.com", "code": "123456", "nickname": "听雨的人" }
```

- `nickname` 可选（1–30 字），仅在自动注册时写入。
- 成功 `201`（新账号，响应含 `"created": true`）或 `200`（已有账号），返回 `{ "ok": true, "token": "...", "expiresAt": 时间戳, "user": {...} }`。
- 失败：`400 invalid_code`；账号被禁用 `403 account_disabled`。
- 设备限制：每个账号最多同时登录 `NOMI_MAX_DEVICES`（默认 3）台未移除的设备。新设备登录超限返回 `403 {"code":"device_limit"}`，需先在旧设备「登录设备」中移除，或登录后在账号管理里移除。同一设备重新登录复用一个设备名额，不重复占用。
- 登录成功后服务端记录 / 更新 `devices` 表（设备名、平台、首次与最近活跃时间）及会话的 `device_id` / IP / User-Agent / `last_seen_at`。

## 4. 当前用户 / 退出

- `GET /api/v1/auth/me`（Bearer）→ `{ "ok": true, "user": {...} }`。客户端用它刷新 PRO 状态与资料；401 时客户端清除本地会话。
- `POST /api/v1/auth/logout`（Bearer）→ 吊销当前 token。

## 5. 修改资料 / 更换邮箱 / 注销

- `POST /api/v1/account`（Bearer，兼容 `PATCH`）：`{ "nickname": "新昵称", "signature": "个性签名" }`，昵称 1–30 字、签名最多 100 字。
- `POST /api/v1/account/email`（Bearer）：`{ "newEmail": "new@example.com", "code": "123456" }`（验证码需先以 `purpose=change_email` 发到新邮箱）。
- `DELETE /api/v1/account`（Bearer）：`{ "code": "123456" }`（`purpose=delete`，绑定当前账号邮箱）。成功删除用户、全部会话、设备、订单 / 权益记录、兑换记录、验证码与云同步数据。

## 6. 登录设备

- `GET /api/v1/account/devices`（Bearer）→

```json
{
  "ok": true,
  "maxDevices": 3,
  "devices": [
    { "deviceId": "a1b2...", "name": "Android Pixel 8", "platform": "android",
      "firstSeen": 1798500000000, "lastSeen": 1798500000000,
      "current": true, "active": true }
  ]
}
```

  当前设备按请求头 `X-Device-Id` 判定。管理员移除或用户移除后该设备会话失效；已失效设备可能短暂出现在列表（`active: false`）。

- `DELETE /api/v1/account/devices`（Bearer）：`{ "deviceId": "..." }`。移除其他设备并吊销其全部会话；不能移除当前设备（`400 cannot_remove_current`）。

## 7. 内容偏好画像（用于 AI 推荐与改进服务）

- `GET /api/v1/account/portrait`（Bearer）→ `{ "ok": true, "portrait": { ... } }`（未填写时为空对象）。
- `POST /api/v1/account/portrait`（Bearer）：提交完整画像，允许字段：

| 字段 | 类型 | 约束 |
| --- | --- | --- |
| `genres` / `themes` / `moods` / `listenTimes` | 字符串数组 | 每项去重、非空，最多 16 项，单项 ≤24 字 |
| `occupation` / `feedback` / `aiVoicePref` | 字符串 | 各 ≤200 字 |
| `allowRecommendations` / `allowAnonymousAnalytics` | 布尔 | 是否允许基于偏好的推荐 / 匿名统计 |

- 其他字段一律忽略（allowlist）；类型不符或超长返回 `400 invalid_portrait`。数据保存在 `users.portrait_json`。
- 只收集偏好标签与主动反馈，**不收集书籍正文、书签内容、音频文件或界面素材**。用户可随时修改或清空。

## 8. NOMI PRO 方案与订单（微信支付）

### 方案

`GET /api/v1/pay/plans` → `{ "ok": true, "payConfigured": true, "wechatPay": true, "plans": [ { "id": "month", "label": "月度 NOMI PRO", "days": 30, "amountFen": 660 }, { "id": "year", "label": "年度 NOMI PRO", "days": 365, "amountFen": 6000 } ] }`

价格与天数以服务端为准：**¥6.6 / 30 天、¥60 / 365 天**。

### 创建订单

`POST /api/v1/pay/orders`（Bearer）：`{ "plan": "month" | "year" }`（忽略客户端传入的价格）。

成功 `201 { "ok": true, "order": { "orderId": "N...", "plan": "month", "amountFen": 660, "days": 30, "status": "pending", "payUrl": "https://nomi-reader.duckdns.org/pay/<orderId>", "mock": false, "expiresAt": ... } }`。

- 未配置微信支付（且未开启开发模拟）返回 `503 pay_not_configured`；客户端提示在线开通暂未开放（第 8.5 节个人收款码赞助默认暂停，不再自动进入收款码流程）。
- 订单 30 分钟有效，超时自动置为 `closed`。

### 查询订单 / 轮询

`GET /api/v1/pay/orders/{orderId}`（Bearer，只能查自己的订单，否则 404 `order_not_found`）。

- 返回订单与最新 `proActive` / `proUntil` / `proPlan`。
- 订单仍为 `pending` 且来自真实微信订单时，服务端会主动向微信查单补偿（防止回调丢失）；若已支付但通知未达，也会幂等入账。已过期则置为 `closed`。

`GET /api/v1/pay/orders`（Bearer）→ 当前账号最近订单列表。

### 支付页面（系统浏览器打开）

`GET /pay/{orderId}`（无需鉴权，页面带 `no-store`）：

- H5 模式：订单为 `pending` 且存在微信 `h5_url` 时 302 跳转微信支付；微信要求移动端浏览器环境。
- Native 模式：展示 `segno` 生成的扫码支付 SVG 页（需安装 `segno`）。
- 已支付：返回「支付成功」提示页；已过期 / 关闭：HTTP 410；未知订单：404。

### 微信支付回调

`POST /api/v1/pay/wechat/notify`（微信服务器调用）：使用微信支付平台证书验签（`Wechatpay-Signature` / `-Timestamp` / `-Nonce` / `-Serial`），AES-256-GCM 解密 `resource`，校验 `mchid`、`appid`、`out_trade_no`、金额、币种与 `trade_state=SUCCESS`，再按 `transaction_id` 唯一性幂等入账。响应微信要求的 `{"code":"SUCCESS","message":"成功"}` 或失败 `{"code":"FAIL","message":"..."}`。

### 入账规则

- `users.pro_until` 为 PRO 唯一权威字段：`pro_until = max(now, 当前到期时间) + 方案天数`（购买顺延）。
- 同一订单重复通知幂等；同一微信交易号不可用于第二个订单（`duplicate_transaction`）；金额不符拒绝（`pay_amount_mismatch`）。
- 每次发放写入 `pro_grants`（来源、方案、天数、关联订单 / 管理员备注、时间）。

### 开发模拟支付（仅测试）

需同时满足 `NOMI_DEV_MODE=1` 与 `NOMI_PAY_MOCK=1`（生产环境启动即报错）。此时 `POST /api/v1/pay/orders` 返回 `mock: true`，调用 `POST /api/v1/pay/mock/{orderId}`（Bearer，仅订单所有者）走与真实回调相同的入账函数 `_apply_payment_success`。

## 8.5 个人收款码赞助（默认暂停；仅 `NOMI_SPONSOR_QR_ENABLED=1` 时启用）

当前没有个体工商户资质，线上通常不配置微信支付；`POST /api/v1/pay/orders` 返回 `503 pay_not_configured`，App 提示在线开通暂未开放。因个人静态收款码用于远程、反复的会员收款存在被举报后触发微信风控（限制收款 / 支付功能，严重时限制账号）的风险，也不符合个人静态码原则上不用于远程经营收款的要求，**个人收款码赞助默认暂停（`NOMI_SPONSOR_QR_ENABLED=0`）**：

- `GET /api/v1/pay/sponsor` 返回 `enabled: false`、`qrUrl: ""`、`manualReview: false` 与暂停提示；
- `GET /sponsor-qr.jpg` 返回 `404 {"ok":false,"code":"sponsor_disabled",...}`；
- `POST /api/v1/pay/sponsor-claims` 与 `POST /api/v1/pay/sponsor-claims/{claimId}/submit` 返回 `403 sponsor_disabled`；
- `GET /api/v1/pay/sponsor-claims`（本人历史记录）、`cancel`、后台列表 / 审核与已有兑换码不受影响。

仅当部署时显式设置 `NOMI_SPONSOR_QR_ENABLED=1`（并自行承担账号 / 合规风险）才启用以下完整流程。金额、天数、方案完全由服务端 `PLANS` 决定；静态个人收款码无法由服务端自动识别到账，依靠「唯一专属备注码 + 用户提交已付款 + 管理员人工核对」完成发放。

### 收款码

- `GET /sponsor-qr.jpg`（无需鉴权，需开启开关）：返回运维放置在 `server/static/sponsor_wechat_qr.jpg` 的个人收款码 JPEG（`Cache-Control: public, max-age=3600`）。仓库已不再附带该文件（原真实收款码已删除，请勿再提交真实收款码）；未开启开关时返回 404 `sponsor_disabled`；已开启但文件缺失时返回 `404 {"ok":false,"code":"not_found","error":"尚未配置收款码"}`，且 `GET /api/v1/pay/sponsor` 返回 `enabled=false`。
- 客户端优先展示服务端收款码（上限 2 MB），下载失败回退内置 `R.drawable.sponsor_wechat_qr`（新版已替换为「在线开通暂未开放」中性占位图，不含真实收款码）。

### 赞助信息

`GET /api/v1/pay/sponsor`（无需鉴权；下例为 `NOMI_SPONSOR_QR_ENABLED=1` 且收款码文件存在时的返回）→

```json
{
  "ok": true,
  "enabled": true,
  "qrUrl": "https://nomi-reader.duckdns.org/sponsor-qr.jpg",
  "manualReview": true,
  "reviewHint": "付款时在备注里填专属备注码；提交后由作者人工核对，一般 24 小时内到账。",
  "plans": [
    { "id": "month", "label": "月度 NOMI PRO", "days": 30, "amountFen": 660, "priceYuan": "6.6" },
    { "id": "year", "label": "年度 NOMI PRO", "days": 365, "amountFen": 6000, "priceYuan": "60" }
  ],
  "wechatPay": false
}
```

### 赞助记录对象

```json
{
  "claimId": "S20261229143000A1B2C3",
  "plan": "year",
  "planLabel": "年度 NOMI PRO",
  "amountFen": 6000,
  "days": 365,
  "remarkCode": "NMA1B2C3",
  "status": "pending",
  "payerName": "微信昵称尾字*圆",
  "userNote": "付了 60",
  "adminNote": "",
  "createdAt": 1798500000000,
  "submittedAt": 1798500060000,
  "reviewedAt": 0
}
```

- `claimId`：`S` + UTC 时间（`YYYYMMDDHHMMSS`）+ 6 位十六进制；`remarkCode`：`NM` + 6 位易读字符（字母表 `ABCDEFGHJKLMNPQRSTUVWXYZ23456789`，去除易混淆的 I / O / 0 / 1），全局唯一。
- 状态机：`created`（已生成备注码，用户尚未声明付款）→ `pending`（用户已提交「我已付款」，待管理员核对）→ `approved` / `rejected`；`created` / `pending` 可由用户 `canceled`。`approved` / `rejected` / `canceled` 为终态。管理后台不提供对已通过记录的在线撤销，如需撤回请走用户详情撤销 PRO。

### 创建 / 列出我的赞助记录

- `POST /api/v1/pay/sponsor-claims`（Bearer）：`{ "plan": "month" | "year" }`。忽略客户端传入的金额。限流 20 次 / 10 分钟。
  - 新记录 `201 { "ok": true, "claim": {...}, "existing": false }`。
  - 该用户已存在 `created` / `pending` 记录时不再新建，直接返回已有记录 `200 { "ok": true, "claim": {...}, "existing": true }`（避免重复发备注码）。
  - 无效方案 `400 invalid_plan`。
- `GET /api/v1/pay/sponsor-claims`（Bearer）→ `{ "ok": true, "claims": [...] }`，仅返回当前账号最近 20 条，按创建时间倒序；包含 `adminNote`（拒绝原因）。

### 提交已付款 / 取消

- `POST /api/v1/pay/sponsor-claims/{claimId}/submit`（Bearer）：`{ "payerName": "微信昵称尾字*圆", "userNote": "选填" }`（各截断至 60 / 200 字）。限流 30 次 / 10 分钟。
  - `created` → `pending`，写入 `submittedAt`；`pending` 下重复提交只会补充非空字段（幂等补充，不改变状态）。
  - `approved` / `rejected` / `canceled` 返回 `409 claim_closed`；非本人或不存在返回 `404 claim_not_found`。
- `POST /api/v1/pay/sponsor-claims/{claimId}/cancel`（Bearer）：空对象 `{}`。
  - 仅 `created` / `pending` 可取消，置为 `canceled`（`adminNote="用户取消"`）；其他状态 `409 claim_closed`；之后可重新创建新记录。

### 管理员核对发放

- `GET /api/v1/admin/sponsor-claims?status=&q=&limit=&offset=`：`status` 可过滤 `created` / `pending` / `approved` / `rejected` / `canceled`（空为全部）；`q` 匹配 `claimId`、`remarkCode`、`userId`、`payerName`、`userNote`、邮箱、昵称；`pending` 优先排序，其余按创建时间倒序。返回 `{ "ok": true, "total": N, "limit": ..., "offset": ..., "claims": [ ...含 userId / email / nickname / proActive / proUntil ] }`。
- `POST /api/v1/admin/sponsor-claims/{claimId}/approve`：`{ "note": "已核对收款" }`（选填）。仅 `pending` 可通过：同一事务内调用与支付相同的 `grant_pro_days` 发放 `PLANS[claim.plan].days` 天并写 `pro_grants`（`source="sponsor_qr"`、`plan=claim.plan`、`order_id=claimId`），随后置 `approved`、写 `reviewedAt` / `reviewedBy=admin` / `adminNote`。重复通过幂等（直接返回当前记录，不重复发放）；非 `pending` 且非 `approved` 返回 `409 claim_not_pending`。
- `POST /api/v1/admin/sponsor-claims/{claimId}/reject`：`{ "note": "未核对到对应款项" }`（`note` 会展示给用户，空则默认「未核对到对应款项」）。仅 `pending` 可拒绝；重复拒绝幂等；`approved` / `rejected` / `canceled` 后再拒绝或再通过返回 `409 claim_not_pending`。拒绝不发放任何权益。
- 管理员操作成功均返回 `{ "ok": true, "claim": {...}, "user": { ...最新用户对象含 proActive / proUntil... } }`。
- `GET /api/v1/admin/stats` 增加 `pendingSponsorClaims` / `sponsorClaims` / `sponsorClaimsApproved`。
- 后台界面：「赞助核验」标签页（默认筛选 `pending`），点「通过并发 PRO」或「拒绝」时用 `prompt` 填写备注。

### 安全与隐私

- 专属备注码仅用于在微信收款记录中匹配到账，不包含账号信息；用户列表接口只返回本人记录，越权一律 404。
- 管理员 `approve` 的发放与状态更新在同一 SQLite 事务中完成；`claimId` / `remarkCode` 均随机不可枚举。
- 隐私政策说明：赞助记录会保存备注码、可选付款提示、核对备注，仅用于发放权益、对账与售后，不会公开展示。

## 9. 兑换码

`POST /api/v1/pay/redeem`（Bearer）：`{ "code": "ABCD-EFGH-IJKL-MNOP" }`（不区分大小写，忽略空白与连字符）。

- 服务端只保存兑换码哈希；校验存在、启用、未过期、总使用次数未达 `max_uses`、当前用户未使用过该码。兑换码必须设置有限有效期，**不支持永久码**：`expires_at <= 0` 一律视为已过期（服务启动 / 自检时会把历史永久码置为当前时间失效）。
- 成功 `200 { "ok": true, "days": 30, "proUntil": ..., "user": {...} }`，按 `max(now, 当前到期) + days` 顺延并写 `pro_grants`；返回的 `user.proActive` 与随后 `GET /auth/me` 均由服务端实时计算，兑换成功后云同步等 PRO 接口立即放行。
- 错误：`404 redeem_invalid`（不存在或已停用）、`400 redeem_expired`（已过期，含历史永久码）、`400 redeem_exhausted`（次数用尽）、`409 redeem_already_used`（本人已用过）。

## 10. 云同步（NOMI PRO 权益，服务端强制校验）

- `GET /api/v1/sync`（Bearer）→ `{ "ok": true, "data": {...}, "updatedAt": ... }`，未同步时 `data` 为 `null`。
- `PUT /api/v1/sync`（Bearer）：提交同步文档 JSON 对象（上限 2 MiB），原样保存并读回。

**服务端校验（每次请求实时计算，不信任客户端标记）**：

- 只有 `users.pro_until > now`（服务器当前时间）的账号才被服务端视为 PRO；兑换码、微信支付、个人收款码赞助、后台补发 / 撤销以及到期都在下一次请求立即生效。
- 未登录 → `401 unauthorized`；已登录但当前不是 PRO → `403 pro_required`，响应 `{"ok":false,"code":"pro_required","error":"该功能为 NOMI PRO 权益，请先开通或兑换会员"}`；读、写请求都会被拒绝，且不会修改云端数据。
- 到期边界：`pro_until == now` 即视为已过期（必须严格大于服务器当前时间）。
- 客户端 `SyncClient` 不以本地缓存决定账号同步是否放行：账号云同步直接请求服务端并展示服务端结果；收到 `403 pro_required` 时刷新 `GET /auth/me` 并提示服务端文案。WebDAV / 自定义 HTTP 为客户端直连，使用前先调用 `GET /auth/me` 由服务端确认 PRO 后再上传 / 拉取。

## 11. 管理后台 API（`X-Admin-Token`）

仅运营方使用，需 `NOMI_ADMIN_TOKEN`；均位于 `/api/v1/admin`，详见 `server/ADMIN_GUIDE.md`：

- `GET /stats`：运营统计（用户数、PRO 用户数、已支付订单数与收入、待支付订单、赞助核验待核对 / 累计 / 已通过数、设备数、兑换码、画像填写人数等）。
- `GET /users?q=&limit=&offset=`、`GET /users/<id>`：用户列表 / 详情；详情包含 PRO 状态与到期时间、订单列表、`proGrants` 发放记录（对应订单 / 管理员操作）、画像、同步概况与登录设备。
- `POST /users/<id>/disable`（`{"disabled":true/false}`）、`DELETE /users/<id>`、`DELETE /users/<id>/devices/<deviceId>`。
- `POST /users/<id>/pro`：`{"action":"grant","days":30,"note":"..."}` 补发 PRO 天数，或 `{"action":"revoke"}` 立即撤销 PRO。
- `GET /orders?status=&q=&limit=&offset=`：订单列表 / 按订单号、用户 ID、邮箱搜索。
- `GET /sponsor-claims?status=&q=&limit=&offset=`、`POST /sponsor-claims/<claimId>/approve`、`POST /sponsor-claims/<claimId>/reject`：个人收款码赞助记录列表 / 通过并自动发放 PRO / 拒绝，契约见第 8.5 节。
- `GET /redeem-codes`、`POST /redeem-codes`（`{"days":30,"count":1,"maxUses":1,"expiresAt":<毫秒时间戳>,"note":""}`，`expiresAt` 必填且必须晚于当前时间，不支持永久码，缺失 / `0` / 已过期 / 非整数返回 `400 invalid_expires`；明文仅在创建时返回一次，列表只返回脱敏信息）、`POST /redeem-codes/reconcile`（修复并失效历史永久码，幂等）、`POST /redeem-codes/<id>/disable`（`{"disabled":true/false}`）、`DELETE /redeem-codes/<id>`。

## 12. 微信支付配置摘要

环境变量（详见 `server/.env.example`）：`NOMI_WECHAT_MCHID`、`NOMI_WECHAT_APPID`、`NOMI_WECHAT_API_V3_KEY`、`NOMI_WECHAT_MERCHANT_SERIAL`、`NOMI_WECHAT_PRIVATE_KEY_PATH`、`NOMI_WECHAT_PLATFORM_CERT_PATH`、`NOMI_WECHAT_PLATFORM_SERIAL`、`NOMI_WECHAT_NOTIFY_URL`、`NOMI_WECHAT_PAY_MODE`（`h5` 默认 / `native`）。依赖 `cryptography`（必需）与 `segno`（仅 native 二维码页）。

## 安全要求

- 会话令牌与兑换码仅存哈希；验证码以带 pepper 的 HMAC 保存；SQL 全部参数化；日志不打印令牌、验证码、密码或完整请求体。
- 支付入账只认服务端验签 / 查单结果；个人收款码赞助只认管理员人工核对后的 `approve`；客户端无法伪造 PRO。
- 限流：验证码每 IP 6 次/分钟、30 次/小时；登录 40 次/10 分钟；管理后台令牌错误 10 次/10 分钟封禁；每日验证码 / 注册额度；Nginx 分层限流与安全响应头。
