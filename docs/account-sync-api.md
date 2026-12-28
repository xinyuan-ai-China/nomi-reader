# 诺眠账号与云同步 API（v1）

客户端固定使用诺眠官方账号服务地址（当前为 `https://nomi-reader.duckdns.org`），用户界面不提供服务器地址输入，登录令牌不会被重定向到第三方服务器；本地调试可修改 `AccountStore.DEFAULT_SERVER_URL` 后重新构建。服务端参考实现位于仓库 `server/`（Python 3 标准库，无第三方依赖）。

## 通用约定

- Base URL：用户填写的地址去掉末尾 `/`；所有接口位于 `/api/v1` 下。
- 请求 / 响应均为 UTF-8 JSON。除特殊说明外，响应为 JSON 对象。
- 认证：`Authorization: Bearer <token>`。
- 成功响应包含 `"ok": true`；错误响应为：

```json
{ "ok": false, "code": "machine_code", "error": "可直接展示给用户的中文说明" }
```

- HTTP 状态码：`400` 参数错误、`401` 未登录或登录失效、`403` 无权操作、`404` 不存在、`409` 冲突、`429` 频率限制、`500` 服务端错误、`503` 邮件服务未配置。
- 时间戳均为 Unix 毫秒（`long`）。
- 用户对象 `user`：

```json
{
  "id": "u_xxxxxxxx",
  "email": "user@example.com",
  "nickname": "听雨的人",
  "signature": "",
  "emailVerified": true,
  "createdAt": 1767225600000,
  "updatedAt": 1767225600000
}
```

## 1. 健康检查

`GET /api/v1/health` → `200`

```json
{ "ok": true, "service": "nomi-account", "mailConfigured": false, "devMode": true }
```

## 2. 发送邮箱验证码

`POST /api/v1/auth/email-code`

请求：

```json
{ "email": "user@example.com", "purpose": "register" }
```

`purpose` 取值：

| purpose | 是否需要 Bearer | 校验 |
| --- | --- | --- |
| `register` | 否 | 邮箱必须尚未注册（已注册返回 409，`error`: `「该邮箱已注册，请直接登录」`） |
| `reset` | 否 | 邮箱必须已注册（未注册返回 404，`error`: `「该邮箱尚未注册」`） |
| `change_email` | 是 | `email` 为**新邮箱**，必须尚未注册；绑定到当前登录用户 |
| `delete` | 是 | `email` 必须等于当前账号邮箱；用于注销账号确认 |

- 验证码为 6 位数字，10 分钟有效，一次性使用，最多尝试 5 次。
- 同一 `邮箱 + purpose` 60 秒内只能发送一次；触发限流返回 `429`，`error` 说明还需等待多少秒。
- 生产模式通过 SMTP 发邮件；`NOMI_DEV_MODE=1` 且未配置 SMTP 时，验证码写入服务端日志并在响应里返回 `devCode`（仅供本地调试和自动化测试）。

成功 `200`：

```json
{ "ok": true, "expiresIn": 600, "devCode": "123456" }
```

（非开发模式不返回 `devCode`。）

## 3. 邮箱注册

`POST /api/v1/auth/register`

```json
{ "email": "user@example.com", "code": "123456", "password": "secret123", "nickname": "听雨的人" }
```

- 校验 `purpose=register` 的验证码（不存在/过期/错误/超限返回 400 `code=invalid_code`）。
- 密码至少 6 位；昵称 1–30 字符（去除首尾空白）。
- 邮箱已存在返回 409。
- 成功后自动登录：`201`

```json
{ "ok": true, "token": "<随机令牌>", "expiresAt": 1769817600000, "user": { ... } }
```

## 4. 邮箱密码登录

`POST /api/v1/auth/login`

```json
{ "email": "user@example.com", "password": "secret123" }
```

成功 `200`，响应结构同注册（`token`、`expiresAt`、`user`）；邮箱或密码错误返回 `401`，`error`: `「邮箱或密码不正确」`。

## 5. 当前用户

`GET /api/v1/auth/me`（Bearer）→ `200`

```json
{ "ok": true, "user": { ... } }
```

令牌缺失/无效/过期返回 `401`。

## 6. 退出登录

`POST /api/v1/auth/logout`（Bearer）→ `200 { "ok": true }`

只吊销当前令牌。令牌已失效时返回 401。

## 7. 修改资料

`POST /api/v1/account`（Bearer；服务端同时兼容 `PATCH /api/v1/account`，Android 客户端统一用 `POST`，避免部分 Java/Android `HttpURLConnection` 不接受 `PATCH` 方法）

```json
{ "nickname": "新昵称", "signature": "新签名" }
```

两个字段均可选；只更新出现的字段。`nickname` 若出现则 1–30 字符（去首尾空白），`signature` 最多 100 字符。成功 `200`：

```json
{ "ok": true, "user": { ... } }
```

## 8. 修改密码

`POST /api/v1/account/password`（Bearer）

```json
{ "currentPassword": "secret123", "newPassword": "newsecret456" }
```

- 校验当前密码（错误返回 400/403，`code=wrong_password`，`error`: `「当前密码不正确」`）；新密码至少 6 位。
- 成功 `200 { "ok": true }`；保留当前令牌，吊销该用户的其他所有会话。

## 9. 更换邮箱

先调用 `POST /api/v1/auth/email-code`（Bearer，`purpose=change_email`，`email=新邮箱`）获取验证码，再：

`POST /api/v1/account/email`（Bearer）

```json
{ "newEmail": "new@example.com", "code": "123456" }
```

校验 `change_email` 验证码与当前用户绑定关系；新邮箱冲突返回 409。成功 `200 { "ok": true, "user": { ... } }`，`user.email` 更新且 `emailVerified=true`。

## 10. 忘记密码（邮箱验证码重置）

先调用 `POST /api/v1/auth/email-code`（无 Bearer，`purpose=reset`，`email=...`），再：

`POST /api/v1/auth/password/reset`

```json
{ "email": "user@example.com", "code": "123456", "newPassword": "newsecret456" }
```

成功 `200 { "ok": true }`；重置后吊销该用户所有会话，客户端需重新登录。

## 11. 注销账号

先调用 `POST /api/v1/auth/email-code`（Bearer，`purpose=delete`，`email=当前账号邮箱`），再：

`DELETE /api/v1/account`（Bearer）

```json
{ "password": "secret123", "code": "123456" }
```

校验密码与 `delete` 验证码（绑定当前用户与当前邮箱）；成功 `200 { "ok": true }`，删除用户、全部会话、验证码和云端同步数据。

## 12. 云同步

需 Bearer。同步文档就是客户端 `SyncClient.exportAll` 导出的 JSON 对象（`version`、`exportedAt`、`account`、`books`、`bookmarks`、`history`、`prefs`），服务端按用户保存最新一份（上限 2 MiB）。

- `GET /api/v1/sync` → 有数据时：

```json
{ "ok": true, "data": { "version": 1, "books": {}, "...": "..." }, "updatedAt": 1767225600000 }
```

  云端尚无数据时：`{ "ok": true, "data": null, "updatedAt": 0 }`。

- `PUT /api/v1/sync`：请求体为同步文档本体（不是包一层 `data` 的包装）：

```json
{ "version": 1, "exportedAt": 1767225600000, "books": {}, "bookmarks": [], "history": [], "prefs": {} }
```

  必须是 JSON 对象；成功 `200 { "ok": true, "updatedAt": 1767225600000 }`。

## 服务端参考实现配置（`server/`）

环境变量：

- `NOMI_HOST`（默认 `127.0.0.1`）、`NOMI_PORT`（默认 `8787`）
- `NOMI_DB`（默认 `server/data/nomi.db`；目录自动创建）
- `NOMI_DEV_MODE=1`：未配置 SMTP 时返回 `devCode`
- SMTP：`NOMI_SMTP_HOST`、`NOMI_SMTP_PORT`（默认 465/587 按 SSL 配置）、`NOMI_SMTP_USER`、`NOMI_SMTP_PASS`、`NOMI_SMTP_FROM`、`NOMI_SMTP_SSL=1|0`、`NOMI_SMTP_STARTTLS=1|0`
- `NOMI_TOKEN_DAYS`（默认 30）、`NOMI_CODE_TTL_SECONDS`（默认 600）、`NOMI_CODE_COOLDOWN_SECONDS`（默认 60）

安全要求：密码使用 PBKDF2-HMAC-SHA256（随机盐，足够迭代次数）；会话令牌与验证码只存哈希；SQL 一律参数化；日志不打印密码、令牌或生产验证码。
