# 诺眠账号 / PRO / 云同步服务端

核心用 **Python 3.12 标准库**（`http.server.ThreadingHTTPServer`、`sqlite3`、`hashlib`、`smtplib` 等）。只有在启用**微信支付**时才需要 `cryptography`（必需）与 `segno`（仅 Native 扫码页），见 `requirements.txt`。接口契约以 [`docs/account-sync-api.md`](../docs/account-sync-api.md) 为准，入口为 `server/nomi_server.py`。

> 正式部署、运营管理后台 `/admin`、微信支付商户配置与备份见 [`ADMIN_GUIDE.md`](ADMIN_GUIDE.md)；生产变量说明见 [`.env.example`](.env.example)。
>
> 许可边界：客户端 AGPL-3.0；本服务（官方账号、云同步、支付、PRO 权益校验、运营后台）为独立闭源运营服务，不随客户端源码授权。

## 本地运行

仓库根目录下：

```powershell
# PowerShell：开发模式 + 模拟支付（未配置 SMTP 时验证码写入 stderr 并在响应中返回 devCode）
$env:NOMI_DEV_MODE = "1"
$env:NOMI_PAY_MOCK = "1"
python server/nomi_server.py
```

```bash
# bash
NOMI_DEV_MODE=1 NOMI_PAY_MOCK=1 python server/nomi_server.py
```

默认监听 `127.0.0.1:8787`，数据库自动创建在 `server/data/nomi.db`（已加入 `.gitignore`）。

- `devCode` 与日志中的验证码仅在 `NOMI_DEV_MODE=1` 且**未配置 SMTP** 时出现，生产环境切勿开启。
- `NOMI_PAY_MOCK=1` 必须同时设置 `NOMI_DEV_MODE=1`，否则启动报 `ValueError`；生产严禁开启。
- 本地测试微信支付验签：`pip install -r server/requirements.txt`（`cryptography`、`segno`）。

## 环境变量

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `NOMI_HOST` / `NOMI_PORT` | `127.0.0.1` / `8787` | 监听地址与端口；生产只监听回环由 Nginx 终止 TLS |
| `NOMI_DB` | `server/data/nomi.db` | SQLite 路径 |
| `NOMI_DEV_MODE` | 关闭 | `1` 开发模式（限流自动关闭；无 SMTP 时返回 `devCode`） |
| `NOMI_TRUST_PROXY` | `0` | 反向代理后设为 `1`，用 `X-Forwarded-For` 做按 IP 限流 |
| `NOMI_RATE_LIMIT` | 生产开启 | `1` 开启应用层 IP 限流；`0` 关闭 |
| `NOMI_SMTP_HOST` / `PORT` / `USER` / `PASS` / `FROM` | 空 / 465 / 空 | SMTP 发信；`NOMI_SMTP_SSL=1`（默认，465）或 `NOMI_SMTP_SSL=0` + `NOMI_SMTP_STARTTLS=1`（587） |
| `NOMI_TOKEN_DAYS` | `30` | 会话有效天数 |
| `NOMI_CODE_TTL_SECONDS` | `600` | 验证码有效期 |
| `NOMI_CODE_COOLDOWN_SECONDS` | `60` | 同邮箱同用途发送冷却（秒） |
| `NOMI_CODE_PEPPER` | 空 | 验证码 HMAC pepper；留空时首次启动随机生成存于 `meta` |
| `NOMI_DAILY_SIGNUP_LIMIT` | `30` | 每日（UTC）新增账号上限；`0` 不限 |
| `NOMI_DAILY_CODE_LIMIT` | `120` | 每日（UTC）验证码发送上限；`0` 不限 |
| `NOMI_MAX_DEVICES` | `3` | 每账号同时在线设备上限；`0` 不限；超限登录返回 `403 device_limit` |
| `NOMI_ADMIN_TOKEN` | 空 | `/admin` 与 `/api/v1/admin/*` 令牌；留空后台不可用 |
| `NOMI_LOG_LEVEL` | `INFO` | 日志级别 |
| `NOMI_WECHAT_MCHID` / `_APPID` / `_API_V3_KEY` / `_MERCHANT_SERIAL` | 空 | 微信支付商户号、AppID、APIv3 密钥、商户证书序列号 |
| `NOMI_WECHAT_PRIVATE_KEY_PATH` / `_PLATFORM_CERT_PATH` / `_PLATFORM_SERIAL` | 空 | 商户私钥 PEM、微信支付平台证书 PEM（及可选序列号） |
| `NOMI_WECHAT_NOTIFY_URL` | `https://nomi-reader.duckdns.org/api/v1/pay/wechat/notify` | 支付回调地址（公网 HTTPS，无查询串） |
| `NOMI_WECHAT_PAY_MODE` | `h5` | `h5`（跳转微信 H5 支付）或 `native`（扫码页，需 `segno`） |
| `NOMI_PAY_MOCK` | `0` | 仅开发：`1` 开启 `POST /api/v1/pay/mock/{orderId}`，必须配合 `NOMI_DEV_MODE=1` |

## 微信支付商户配置摘要

1. 在微信支付商户平台开通 **H5 支付**（或 Native 支付），绑定 AppID，配置 H5 支付域名 `nomi-reader.duckdns.org`。
2. 下载商户 API 证书得到 `apiclient_key.pem`；下载 / 获取「微信支付平台证书」（或微信支付公钥证书）。
3. 把证书放到宿主机 `/opt/nomi-secrets/`（仅 root 可读、权限 `600`），在 `docker-compose.yml` 中以只读方式挂载到容器 `/secrets`（`/opt/nomi-secrets:/secrets:ro`）。
4. 在 `server/.env` 填写 `NOMI_WECHAT_*` 变量；重启后 `GET /api/v1/health` 的 `wechatPay` 应为 `true`、`payConfigured` 为 `true`。
5. 微信支付商户平台 → 产品中心 → 开发配置：支付回调配置为 `https://nomi-reader.duckdns.org/api/v1/pay/wechat/notify`（与 `NOMI_WECHAT_NOTIFY_URL` 一致）。
6. 没有商户凭据时只能用 `NOMI_DEV_MODE=1` + `NOMI_PAY_MOCK=1` 在开发环境走通「下单 → 模拟支付 → 服务端入账 → 客户端轮询到账」。

## curl 示例（开发模式）

```bash
BASE=http://127.0.0.1:8787

# 0. 健康检查
curl -s $BASE/api/v1/health

# 1. 发送登录验证码（开发模式响应含 devCode；仅 login / change_email / delete）
curl -s -X POST $BASE/api/v1/auth/email-code \
  -H 'Content-Type: application/json' -d '{"email":"user@example.com","purpose":"login"}'

# 2. 验证码登录 / 自动注册（首次 201 自动注册，之后 200）
TOKEN=$(curl -s -X POST $BASE/api/v1/auth/login-code \
  -H 'Content-Type: application/json' \
  -H 'X-Device-Id: dev-local-1' -H 'X-Device-Name: Android Local' \
  -d '{"email":"user@example.com","code":"123456","nickname":"听雨的人"}' | python -c 'import json,sys;print(json.load(sys.stdin)["token"])')

# 3. 当前用户（含 proActive / proUntil / proPlan / proSource）
curl -s $BASE/api/v1/auth/me -H "Authorization: Bearer $TOKEN"

# 4. 修改资料 / 更换邮箱（先发 purpose=change_email 验证码到新邮箱）/ 注销（purpose=delete 验证码）
curl -s -X POST $BASE/api/v1/account -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"nickname":"新昵称","signature":"好好睡觉"}'
curl -s -X DELETE $BASE/api/v1/account -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"code":"123456"}'

# 5. 登录设备
curl -s $BASE/api/v1/account/devices -H "Authorization: Bearer $TOKEN" -H 'X-Device-Id: dev-local-1'
curl -s -X DELETE $BASE/api/v1/account/devices -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"deviceId":"dev-other"}'

# 6. 内容偏好画像
curl -s -X POST $BASE/api/v1/account/portrait -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"genres":["悬疑","历史"],"moods":["睡前"],"allowRecommendations":true,"allowAnonymousAnalytics":false}'

# 7. NOMI PRO：下单 → 模拟支付（仅 dev+mock）→ 查单
ORDER=$(curl -s -X POST $BASE/api/v1/pay/orders -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"plan":"month"}' | python -c 'import json,sys;print(json.load(sys.stdin)["order"]["orderId"])')
curl -s -X POST $BASE/api/v1/pay/mock/$ORDER -H "Authorization: Bearer $TOKEN"
curl -s $BASE/api/v1/pay/orders/$ORDER -H "Authorization: Bearer $TOKEN"

# 8. 兑换码（由管理后台生成）
curl -s -X POST $BASE/api/v1/pay/redeem -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"code":"ABCD-EFGH-IJKL-MNOP"}'

# 9. 云同步（上限 2 MiB）
curl -s -X PUT $BASE/api/v1/sync -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"version":1,"exportedAt":1767225600000,"books":{},"bookmarks":[],"history":[],"prefs":{}}'
curl -s $BASE/api/v1/sync -H "Authorization: Bearer $TOKEN"

# 10. 退出（吊销当前 token）
curl -s -X POST $BASE/api/v1/auth/logout -H "Authorization: Bearer $TOKEN"
```

旧密码接口（`/auth/register`、`/auth/login`、`/account/password`、`/auth/password/reset`）已移除，访问返回 404。

## 支付入账与安全

- 微信回调 `POST /api/v1/pay/wechat/notify`：平台证书验签 → AES-256-GCM 解密 → 校验 `mchid` / `appid` / `out_trade_no` / 金额 / 币种 / `trade_state` → 交易号唯一性与订单幂等 → 顺延 `users.pro_until` 并写入 `pro_grants`。
- 轮询 `GET /api/v1/pay/orders/{id}` 时若订单仍 `pending` 且为真实微信订单，服务端会主动向微信查单补偿并幂等入账；超过 30 分钟未支付的订单一律置为 `closed`（含模拟订单）。
- `pro_until` 是 PRO 唯一权威字段；客户端只读服务端返回的 `proActive / proUntil / proPlan / proSource`，本地无法伪造。
- 兑换码只存哈希，每人每码一次，受总次数与停用 / 过期限制。

## 反向代理与 HTTPS

服务本身只提供明文 HTTP；公网部署放在 Nginx 后，`NOMI_HOST=127.0.0.1` 或 Docker 端口映射只绑 `127.0.0.1:8787`；`NOMI_TRUST_PROXY=1`。生产 Nginx 配置见 `server/deploy/nginx-nomi.conf`（HTTPS、HSTS、严格 CSP、分层限流、隐藏文件拦截）。`/` 为纯静态介绍页，`/pay/*` 为支付跳转 / 扫码页，`/admin` 为运营后台，`/api/v1/*` 为接口。

不要在代理层记录请求体；应用日志只记录方法、路径与状态码，不打印令牌、验证码或请求体。

## 数据表与安全

- 表：`users`（含 `pro_until / pro_plan / pro_source / portrait_json / portrait_updated_at / disabled`）、`sessions`（含 `device_id / device_name / ip / user_agent / last_seen_at`）、`devices`、`email_codes`、`sync_docs`、`orders`、`pro_grants`、`redeem_codes`、`redeem_redemptions`、`meta`。
- SQLite 开启 WAL、`foreign_keys=ON`、`busy_timeout`，每请求独立短连接，写操作 `BEGIN IMMEDIATE`，SQL 全部参数化。
- 会话令牌仅存 SHA-256 哈希；验证码仅存带 pepper 的 HMAC；兑换码仅存哈希。
- 备份：停服复制 `nomi.db` 及 `-wal` / `-shm`，或 `sqlite3 nomi.db ".backup '/var/backups/nomi/nomi-$(date +%F).db'"`。

## 测试

```bash
python -m unittest discover -s server/tests -v
```

测试在临时目录与 `127.0.0.1` 随机端口启动真实 HTTP 服务（`dev_mode=True`），覆盖：健康检查、仅验证码登录 / 自动注册 / 旧密码路由 404、账号资料 / 改邮箱 / 验证码注销、登录设备上限与移除、内容偏好画像校验、模拟支付下单 / 入账 / 顺延 / 过期关闭 / 金额与交易号校验、支付页、管理后台鉴权 / 用户详情 / PRO 补发撤销 / 兑换码生命周期 / 订单统计、配置解析。安装 `cryptography` 后额外测试微信支付回调验签与解密（未安装则跳过）。
