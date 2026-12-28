# 诺眠账号与云同步服务端（参考实现）

仅使用 **Python 3.12 标准库**（`http.server.ThreadingHTTPServer`、`sqlite3`、`hashlib.pbkdf2_hmac`、`smtplib` 等），无任何第三方依赖。接口契约以 [`docs/account-sync-api.md`](../docs/account-sync-api.md) 为准，入口为 `server/nomi_server.py`。

> 正式部署、运营管理后台 `/admin` 使用与备份见 [`ADMIN_GUIDE.md`](ADMIN_GUIDE.md)。

## 本地运行

仓库根目录下：

```powershell
# PowerShell：开发模式（未配置 SMTP 时验证码打印到 stderr 并在响应中返回 devCode）
$env:NOMI_DEV_MODE = "1"
python server/nomi_server.py
```

```bash
# bash
NOMI_DEV_MODE=1 python server/nomi_server.py
# 也可以作为模块运行（可选）
NOMI_DEV_MODE=1 python -m server.nomi_server
```

默认监听 `127.0.0.1:8787`，数据库自动创建在 `server/data/nomi.db`（目录自动创建，已加入 `.gitignore`）。

> 安卓模拟器访问宿主机可用 `http://10.0.2.2:8787`；真机请改用局域网地址或反向代理的 HTTPS 域名。
> `devCode` 与日志中的验证码仅在 `NOMI_DEV_MODE=1` 且**未配置 SMTP** 时出现，生产环境切勿开启开发模式。

## 环境变量

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `NOMI_HOST` | `127.0.0.1` | 监听地址；生产建议只监听回环地址并由反向代理终止 TLS |
| `NOMI_PORT` | `8787` | 监听端口 |
| `NOMI_DB` | `server/data/nomi.db` | SQLite 数据库文件路径；相对路径相对于启动时的工作目录 |
| `NOMI_DEV_MODE` | 关闭 | `1` 开启开发模式；仅在未配置 SMTP 时返回 `devCode` 并写日志 |
| `NOMI_SMTP_HOST` | 空 | SMTP 主机；留空视为未配置邮件服务 |
| `NOMI_SMTP_PORT` | `465`（SSL 开启）/ `587`（SSL 关闭） | SMTP 端口 |
| `NOMI_SMTP_USER` | 空 | SMTP 登录用户名；留空则不执行 `AUTH` |
| `NOMI_SMTP_PASS` | 空 | SMTP 密码 / 授权码 |
| `NOMI_SMTP_FROM` | 用户名，否则 `noreply@localhost` | 发件人地址 |
| `NOMI_SMTP_SSL` | `1` | `1` 使用隐式 TLS（`SMTP_SSL`，通常 465 端口） |
| `NOMI_SMTP_STARTTLS` | `0` | `1` 在明文连接上执行 `STARTTLS`（通常配合 `NOMI_SMTP_SSL=0`、587 端口） |
| `NOMI_TOKEN_DAYS` | `30` | 登录会话有效天数 |
| `NOMI_CODE_TTL_SECONDS` | `600` | 邮箱验证码有效期（秒） |
| `NOMI_CODE_COOLDOWN_SECONDS` | `60` | 同一 `邮箱 + purpose` 的发送冷却（秒）；`0` 关闭冷却，主要供测试使用 |
| `NOMI_CODE_PEPPER` | 空 | 可选，验证码 HMAC 的服务端 pepper；留空时首次启动随机生成并保存于数据库 `meta` 表 |
| `NOMI_PBKDF2_ITERATIONS` | `210000` | 可选，PBKDF2 迭代次数（最低 `10000`）；生产请保持默认值 |
| `NOMI_TRUST_PROXY` | `0` | 位于可信反向代理（Nginx/Caddy）后设为 `1`，允许用 `X-Forwarded-For` 做按 IP 限流 |
| `NOMI_DAILY_SIGNUP_LIMIT` | `30` | 每日（UTC）最多新增注册账号数；达到后新邮箱不能注册/发送登录验证码，老用户登录不受影响；`0` 不限 |
| `NOMI_DAILY_CODE_LIMIT` | `120` | 每日（UTC）最多发送验证码数；用于控制在 Brevo 免费额度内并防刷；`0` 不限 |
| `NOMI_RATE_LIMIT` | 生产开启 | `1` 开启应用层 IP 限流（验证码 / 登录 / 注册 / 管理后台爆破防护）；`0` 关闭；`NOMI_DEV_MODE=1` 时自动关闭 |
| `NOMI_ADMIN_TOKEN` | 空 | 运营管理后台 `/admin` 与 `/api/v1/admin/*` 的管理员令牌；留空则管理后台不可用；生产环境请设置为长随机字符串 |
| `NOMI_LOG_LEVEL` | `INFO` | 日志级别（`DEBUG`/`INFO`/`WARNING`/`ERROR`） |

### SMTP 配置示例

```bash
# 465 隐式 TLS（默认）
NOMI_SMTP_HOST=smtp.example.com NOMI_SMTP_USER=noreply@example.com NOMI_SMTP_PASS=授权码 \
  python server/nomi_server.py

# 587 STARTTLS
NOMI_SMTP_HOST=smtp.example.com NOMI_SMTP_PORT=587 NOMI_SMTP_SSL=0 NOMI_SMTP_STARTTLS=1 \
NOMI_SMTP_USER=noreply@example.com NOMI_SMTP_PASS=授权码 python server/nomi_server.py
```

- 设置了 `NOMI_SMTP_HOST` 即视为已配置邮件服务；即使同时开启 `NOMI_DEV_MODE=1` 也走 SMTP，且响应不含 `devCode`。
- 未配置 SMTP 且**非**开发模式：`POST /api/v1/auth/email-code` 返回 `503 {"ok":false,"code":"mail_not_configured","error":"邮件服务未配置，请联系管理员"}`；`GET /api/v1/health` 仍正常返回 `200`。
- SMTP 连接/认证/发送失败：返回 `502 {"ok":false,"code":"mail_send_failed","error":"验证码邮件发送失败，请稍后重试"}`，待发送的验证码记录会立即删除（既不会留下可用验证码，也不会占用冷却时间，不影响此前已发送且仍有效的验证码）。

## curl 示例

```bash
BASE=http://127.0.0.1:8787

# 1. 健康检查
curl -s $BASE/api/v1/health

# 2. 获取注册验证码（开发模式响应含 devCode）
curl -s -X POST $BASE/api/v1/auth/email-code \
  -H 'Content-Type: application/json' \
  -d '{"email":"user@example.com","purpose":"register"}'
# => {"ok":true,"expiresIn":600,"devCode":"123456"}

# 3. 注册并自动登录（201，返回 token / expiresAt / user）
curl -s -X POST $BASE/api/v1/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"email":"user@example.com","code":"123456","password":"secret123","nickname":"听雨的人"}'

# 4. 登录（把返回的 token 存入变量）
TOKEN=$(curl -s -X POST $BASE/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"email":"user@example.com","password":"secret123"}' | python -c 'import json,sys;print(json.load(sys.stdin)["token"])')

# 5. 当前用户 / 修改资料
curl -s $BASE/api/v1/auth/me -H "Authorization: Bearer $TOKEN"
curl -s -X POST $BASE/api/v1/account -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"nickname":"新昵称","signature":"好好睡觉"}'
# 说明：服务端同时兼容 PATCH /api/v1/account；Android 客户端统一使用 POST，避免部分 Java/Android HttpURLConnection 不接受 PATCH。

# 6. 云同步：上传同步文档本体（上限 2 MiB），再读取
curl -s -X PUT $BASE/api/v1/sync -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"version":1,"exportedAt":1767225600000,"account":{},"books":{},"bookmarks":[],"history":[],"prefs":{}}'
curl -s $BASE/api/v1/sync -H "Authorization: Bearer $TOKEN"

# 7. 退出登录（只吊销当前 token）
curl -s -X POST $BASE/api/v1/auth/logout -H "Authorization: Bearer $TOKEN"
```

其余流程：修改密码 `POST /api/v1/account/password`；换邮箱先以 Bearer 请求 `purpose=change_email`（`email` 为新邮箱）的验证码，再 `POST /api/v1/account/email`；忘记密码先请求 `purpose=reset` 验证码（无 Bearer），再 `POST /api/v1/auth/password/reset`；注销账号先以 Bearer 请求 `purpose=delete`（`email` 为当前账号邮箱）的验证码，再 `DELETE /api/v1/account`。

## 反向代理与 HTTPS

服务本身只提供明文 HTTP，**公网部署请放在 HTTPS 反向代理之后**（Caddy / Nginx / Traefik 等），并让 `NOMI_HOST=127.0.0.1` 仅监听本机。客户端填写的服务地址即反向代理的 HTTPS 域名（例如 `https://nomi.example.com`）。

Nginx 示例：

```nginx
server {
    listen 443 ssl http2;
    server_name nomi.example.com;
    ssl_certificate     /etc/letsencrypt/live/nomi.example.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/nomi.example.com/privkey.pem;

    client_max_body_size 3m;   # 同步文档上限 2 MiB，留出余量

    location /api/v1/ {
        proxy_pass http://127.0.0.1:8787;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto https;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_read_timeout 60s;
    }
}
```

不要在代理层记录请求体（其中包含密码、令牌与验证码）；应用自身的访问日志只记录方法、路径（不含查询串）与状态码，不打印请求体。服务不会自动申请证书，也不会处理限流以外的防滥用策略，公网部署可在代理层追加连接/请求频率限制。

## 数据与安全说明

- 表：`users`、`sessions`、`email_codes`、`sync_docs`、`meta`；SQLite 开启 WAL、`foreign_keys=ON`、`busy_timeout`，每个请求使用独立短连接，写操作使用 `BEGIN IMMEDIATE` 事务，全部 SQL 参数化。
- 密码：PBKDF2-HMAC-SHA256，随机 16 字节盐，默认 210000 次迭代；存储格式 `pbkdf2_sha256$<iterations>$<salt_hex>$<digest_hex>`。
- 会话令牌：`secrets.token_urlsafe(32)`，数据库仅保存 SHA-256 哈希；验证码：6 位数字，数据库仅保存带 pepper 的 HMAC-SHA256，并绑定 `purpose + email + userId`。
- 验证码 10 分钟有效、一次性使用、最多尝试 5 次；重发会作废旧验证码；冷却按规范化后的 `邮箱 + purpose` 计算并持久化。
- 修改密码保留当前令牌并吊销其他会话；重置密码吊销全部会话；注销账号删除用户及其全部会话、验证码和同步数据。
- 备份：停止服务后复制 `nomi.db`（以及运行中可能存在的 `-wal`/`-shm` 文件），或使用 `sqlite3` 的在线备份命令。

### 实现约定（契约未明确处的取舍）

- 错误响应统一为 `{"ok":false,"code":"...","error":"..."}`，不额外添加字段。`400 wrong_password` 用于修改密码/注销账号时当前密码错误（契约允许 400 或 403）。
- 请求体超过限制返回 `413 payload_too_large`（同步文档按原始请求体字节数计算，上限恰好 `2 * 1024 * 1024` 字节）；不支持的路径返回 `404 not_found`；已知路径但方法不支持返回 `405 method_not_allowed` 并带 `Allow` 头；`Content-Type` 不强制校验，但响应始终为 UTF-8 JSON。
- 邮箱按“去首尾空白 + 转小写”规范化；仅支持 ASCII 邮箱地址（不支持国际化域名/Unicode 本地部分），最长 254 字符。密码长度 6–256；昵称去首尾空白后 1–30 字符；签名不裁剪、最多 100 字符。
- 验证码 `change_email` 与 `delete` 均绑定当前用户 ID；`reset` 绑定账号 ID；`delete` 还要求提交邮箱等于当前账号邮箱。错误验证码次数达到 5 次后该验证码锁定，需重新获取。
- 同步文档必须是 JSON 对象；服务端解析后以紧凑 UTF-8 JSON 重新序列化保存并原样读回（不接受 `NaN`/`Infinity`）。
- 登录失败、注册已存在邮箱等错误不区分具体原因以外的信息；`GET /api/v1/health` 返回的 `mailConfigured` 表示服务是否具备发信通道。

## 测试

```bash
python -m unittest discover -s server/tests -v
```

测试仅用标准库 `unittest`，在临时目录与 `127.0.0.1` 随机端口上启动真实 HTTP 服务，覆盖健康检查、验证码校验/冷却/次数限制/过期、注册登录、会话失效、资料修改、改密码、换邮箱、重置密码、注销账号、云同步（含 2 MiB 边界）、邮件未配置/发送失败、错误响应格式、并发请求、环境变量解析以及 `python server/nomi_server.py` 入口。
