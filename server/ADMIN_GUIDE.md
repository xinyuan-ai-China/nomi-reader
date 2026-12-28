# 诺眠账号服务与运营管理后台 · 部署运营指南（v1.0.0）

本指南用于把 `server/nomi_server.py`（Python 3.12 标准库，无第三方依赖）正式部署到一台公网服务器，
提供**邮箱验证码登录 / 自动注册、云同步、运营管理后台 `/admin`**。客户端只需在「邮箱验证码登录 / 注册」里填写
`https://你的域名` 即可。

---

## 1. 准备条件

1. 一台云服务器（1 核 1G 即可，1C2G 更稳；Ubuntu 22.04/24.04 或 Debian 12）。
2. 一个域名，解析 A 记录到服务器公网 IP（中国大陆服务器需先完成 ICP 备案；海外服务器无需备案但访问速度受网络影响）。
3. 一个 SMTP 邮箱账号用于发送 6 位验证码：
   - 推荐：企业邮 / 腾讯企业邮 / 阿里云邮件推送 / Brevo / Resend（免费额度足够小规模运营）；
   - QQ 邮箱需开启 SMTP 并使用“授权码”而非 QQ 密码；
   - 发件域名建议配置 SPF / DKIM，降低进垃圾箱概率。
4. 防火墙放行 80 / 443（HTTPS 由 Nginx 或 Caddy 终止 TLS，Python 服务只监听本机 8787）。

---

## 2. 方式 A：Docker Compose 一键部署（推荐）

```bash
# 1) 拉代码
git clone https://github.com/xinyuan-ai-China/nomi-reader.git /opt/nomi
cd /opt/nomi/server

# 2) 生成管理员令牌，并填写 SMTP
cp .env.example .env
python3 -c "import secrets;print(secrets.token_urlsafe(32))"   # 把输出填入 NOMI_ADMIN_TOKEN
nano .env

# 3) 启动
docker compose up -d --build
docker compose logs -f nomi-server
curl http://127.0.0.1:8787/api/v1/health
```

数据持久化在 Docker 卷 `nomi_data` 中（容器内 `/data/nomi.db`）。

## 3. 方式 B：systemd 直接运行

```bash
sudo useradd --system --create-home nomi
sudo mkdir -p /opt/nomi /var/lib/nomi /etc/nomi
# 把仓库复制到 /opt/nomi（或仅复制 server/nomi_server.py 到 /opt/nomi/server/）
sudo cp /opt/nomi/server/deploy/nomi.service /etc/systemd/system/nomi.service
sudo cp /opt/nomi/server/.env.example /etc/nomi/nomi.env
sudo nano /etc/nomi/nomi.env      # 设置 NOMI_DB=/var/lib/nomi/nomi.db、NOMI_ADMIN_TOKEN、SMTP
sudo chown -R nomi:nomi /var/lib/nomi /opt/nomi
sudo systemctl daemon-reload
sudo systemctl enable --now nomi
sudo systemctl status nomi
```

## 4. 配置 HTTPS 反向代理（必须）

手机客户端要求 HTTPS（本地调试除外）。两种任选：

- **Caddy（最简单，自动申请证书）** `/etc/caddy/Caddyfile`：

```caddy
nomi.example.com {
    reverse_proxy 127.0.0.1:8787
}
```

- **Nginx + certbot**：参考 `server/deploy/nginx-nomi.conf`，先 `certbot --nginx -d nomi.example.com` 申请证书；
  `nginx -t && systemctl reload nginx`。

验证：浏览器打开 `https://nomi.example.com/admin` 应出现「诺眠 · 运营管理后台」登录页。

---

## 5. 运营管理后台 `/admin` 使用说明

1. 打开 `https://你的域名/admin`，输入环境变量 `NOMI_ADMIN_TOKEN` 中配置的令牌（令牌只保存在当前浏览器 localStorage）。
2. **数据统计卡片**：用户总数、近 7 天新增、7 天活跃用户、已同步用户、书签总数、同步数据量、已禁用用户、平均播放语速、主题偏好分布。
3. **用户列表**：按邮箱 / 昵称 / 用户 ID 搜索；显示状态（正常 / 已禁用）、是否已同步、注册时间、最近同步时间。
4. **用户详情**：点击任意用户查看邮箱验证状态、活跃会话数、同步概况（书籍进度 / 书签 / 历史数量）、偏好信息（主题、字体、字号、语速、音调等 `prefs`）与完整同步 JSON。
5. **禁用 / 恢复账号**：禁用后该用户所有登录会话立即失效，后续验证码发送、验证码登录、鉴权接口均返回 403「账号已被禁用，请联系管理员」；恢复后可正常登录。
6. **删除用户**：永久删除该用户账号、全部会话、云同步数据与验证码记录，不可恢复；如该用户有违法/侵权内容投诉，请先保存必要证据。

管理 API（均需请求头 `X-Admin-Token: <NOMI_ADMIN_TOKEN>`，或 `Authorization: Bearer <token>`）：

| 方法与路径 | 作用 |
| --- | --- |
| `GET /api/v1/admin/stats` | 运营统计 |
| `GET /api/v1/admin/users?q=&limit=50&offset=0` | 用户列表 / 搜索 |
| `GET /api/v1/admin/users/<id>` | 用户详情 + 偏好 + 同步数据 |
| `POST /api/v1/admin/users/<id>/disable` | body `{"disabled":true/false}` 禁用 / 恢复 |
| `DELETE /api/v1/admin/users/<id>` | 删除用户及云端数据 |

---

## 6. 客户端登录与云同步验证

1. 安装 v1.0.0 APK，在登录页或「我的 → 账号」点击「邮箱验证码登录 / 注册」。
2. 账号服务地址填写 `https://你的域名`，输入邮箱 → 点「发送邮箱验证码」→ 查收 6 位验证码 → 输入验证码（可选昵称）→「验证码登录 / 注册」。
3. 首次验证的邮箱自动注册并登录；再次登录同一邮箱直接登录。
4. 登录后到「我的 → 同步与备份」开启「账号云同步」（需要 NOMI PRO 权益，可在「NOMI PRO」中赞助或输入兑换码），同步后后台 `/admin` 即可看到该用户的同步概况与偏好信息。

---

## 7. 日常运维与安全

- **备份**（每天至少一次，SQLite 需用在线备份避免 WAL 不一致）：
  ```bash
  sqlite3 /var/lib/nomi/nomi.db ".backup '/var/backups/nomi-$(date +%F).db'"
  ```
- **查看日志**：`docker compose logs -f nomi-server` 或 `journalctl -u nomi -f`；生产环境 `NOMI_DEV_MODE=0`，切勿把验证码打印到日志。
- **更新服务端**：备份数据库 → 拉取新代码 → `docker compose up -d --build` 或重启 systemd 服务。
- **令牌安全**：`NOMI_ADMIN_TOKEN` 使用至少 32 位随机串，定期更换；不要把 `.env`、数据库文件提交到 Git。
- **SMTP 风控**：同一邮箱同一用途有 60 秒发送冷却与每日 SMTP 限额，请使用独立发件账号并关注退信率。
- **合规提示**：运营方作为账号服务与云同步数据的处理者，应按《用户协议》《隐私政策》取得用户同意，仅在必要范围保存数据，及时响应用户查阅 / 删除请求；如服务器在中国大陆，需完成 ICP 备案及公安联网备案（按当地要求）。

---

## 8. 免费大型云服务商部署推荐（低成本 + 基础防攻击）

### 8.1 推荐组合
1. **Cloudflare 免费版**（DNS 代理橙云 + 免费 DDoS 防护 + 免费 SSL + Bot Fight Mode + 可配 1 条免费 Rate Limiting 规则）
2. **免费/低成本源站**（任选其一）：
   - **Oracle Cloud Always Free**：ARM Ampere 虚拟机（额度高、长期免费，需绑卡验证且热门区域可能缺货）
   - **Google Cloud Free Tier**：e2-micro 实例（限 us-west1 / us-central1 / us-east1，30GB 标准盘 + 每月 1GB 免费出网流量，需绑卡）
   - **AWS / Azure 新用户免费层**：通常 12 个月免费，注意公网流量与磁盘超出计费
   - **国内轻量云活动机**（阿里云/腾讯云新人约 30–100 元/年，适合大陆访问；需 ICP 备案与实名）
   - 不建议用 Render 免费 Web Service（15 分钟无访问休眠且无持久磁盘，SQLite 会丢数据）；Fly.io/Railway 免费额度已大幅收紧；Cloudflare Workers 不能直接运行本 Python 标准库 + SQLite 服务端（需要改写）。
3. 源站只通过 Nginx / Caddy 暴露 80/443，Docker 端口只绑定 `127.0.0.1:8787`。

### 8.2 Cloudflare 免费版设置步骤（防 DDoS / 扫库 / 暴力破解）
1. 域名 NS 接入 Cloudflare，添加 A 记录指向源站 IP，代理状态设为 **Proxied（橙云）**，隐藏真实源站 IP。
2. SSL/TLS 模式设为 **Full (strict)**；源站用 Let's Encrypt 或 Cloudflare Origin Certificate（15 年免费）。
3. Security → Bots → 开启 **Bot Fight Mode**；Security → WAF → 开启托管规则（免费套餐可用规则按 Cloudflare 当期政策为准）。
4. Security → WAF → Rate limiting rules 新建规则（免费 1 条）：
   - 路径匹配 `/api/v1/auth/*` 或 `/admin*`，同一 IP 每 1 分钟超过 20 次 → Block 10 分钟（应用层也内置了验证码/登录/管理员令牌失败限流，两层叠加）。
5. 源站防火墙/云安全组只允许 Cloudflare IP 段访问 80/443（可搜索 Cloudflare 官方 IP ranges 定期更新），SSH 22 仅允许自己的 IP / 使用密钥登录。
6. 可选：Cloudflare Access（Zero Trust 免费 50 用户）保护 `/admin*`，只允许你的邮箱通过邮箱验证码访问后台。

### 8.3 源站与应用层加固（已内置）
- **应用层限流（`NOMI_RATE_LIMIT=1`，生产默认开启，dev 模式自动关闭）**：
  - 发送验证码：每 IP 6 次/分钟、30 次/小时（另有同邮箱同用途 60 秒冷却与 5 次错误上限）；
  - 验证码登录：每 IP 40 次/10 分钟；密码登录 30 次/10 分钟；注册 20 次/10 分钟；
  - 管理后台：每 IP 180 次/分钟，管理员令牌错误 10 次/10 分钟即暂时封禁并返回 429。
- **Nginx 限速**（见 `server/deploy/nginx-nomi.conf`）：`limit_req` 对 `/api/v1/auth/` 30 次/分钟、`/admin` 20 次/分钟、普通接口 10 次/秒；`limit_conn` 每 IP 并发 20；请求体上限 3MB；隐藏文件 / `.db` / `.sqlite` / `.env` / `.bak` 拒绝访问。
- **安全响应头**：HSTS、`X-Frame-Options: DENY`、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer`、`Permissions-Policy`，管理后台带严格 CSP。
- **连接防护**：请求处理线程 15 秒超时，防慢速连接占用；管理后台与 API 均 `Cache-Control: no-store`。
- **密钥安全**：`NOMI_ADMIN_TOKEN` 用 32 位以上随机串并定期更换；不要把 `.env`、`server/data/` 数据库与备份提交 Git；`NOMI_DEV_MODE=0`。
- **系统层**：Ubuntu/Debian 开启 `unattended-upgrades` 自动安全更新；安装 `fail2ban` 监控 SSH / Nginx 429/401 日志；禁止 root 密码 SSH 登录；Docker 容器以非 root 用户运行（Dockerfile 已配置 uid 10001）。
- **数据与备份**：每天用 `sqlite3 /var/lib/nomi/nomi.db ".backup '/var/backups/nomi-$(date +%F).db'"` 备份并复制到异地（如 Cloudflare R2 / Backblaze B2 免费额度或本地）；定期检查磁盘与日志。
- **SMTP 保护**：使用独立发件账号 / 应用专用密码，控制发信频率，避免账号被盗用群发；SMTP 凭据只放在服务端环境变量中。
- **客户端侧**：登录 / 注册仅走邮箱验证码，客户端不保存密码；管理员令牌只保存在管理后台浏览器 localStorage，建议在可信设备使用并及时退出。

### 8.4 快速上线命令（Docker Compose）
```bash
cd /opt/nomi/server
cp .env.example .env && nano .env    # 设置 NOMI_ADMIN_TOKEN / SMTP / NOMI_TRUST_PROXY=1 / NOMI_RATE_LIMIT=1
docker compose up -d --build
# Nginx 配置放到 /etc/nginx/sites-available/nomi.conf，certbot 申请证书后 reload
curl -I https://nomi.example.com/admin   # 应返回 200 且带 CSP / X-Frame-Options 等安全头
```

---

## 9. 使用 Brevo 免费 SMTP + 每日注册/验证码额度（推荐正式运营）

### 9.1 为什么用 Brevo
- 免费额度约 **300 封/天**（以 Brevo 当期政策为准），足够小规模运营；
- 专业事务邮件通道，送达 Gmail / Outlook / QQ / 163 比个人 QQ 邮箱稳定；
- 可查看投递日志、退信与统计，不占用个人邮箱，不会被个人邮箱风控连坐。

### 9.2 Brevo 配置步骤
1. 注册 `https://www.brevo.com/`，进入 **Senders, Domains & Dedicated IPs → Senders** 添加并验证发件邮箱（推荐用自己的域名邮箱，并配置域名的 SPF / DKIM / DMARC）。
2. 右上角头像 → **SMTP & API → SMTP**，复制 **SMTP key**（形如 `xsmtpsib-...`）和登录名（通常是 Brevo 账号邮箱）。
3. 修改服务器 `server/.env`：

```env
NOMI_SMTP_HOST=smtp-relay.brevo.com
NOMI_SMTP_PORT=587
NOMI_SMTP_USER=你的Brevo登录邮箱
NOMI_SMTP_PASS=xsmtpsib-你的SMTP-key
NOMI_SMTP_FROM=已验证的发件邮箱
NOMI_SMTP_SSL=0
NOMI_SMTP_STARTTLS=1
```

4. 重启：`docker compose up -d --build`；后台日志应显示 `mailConfigured=True`。

### 9.3 每日注册与验证码额度（已内置）
在 `.env` 中设置：

```env
NOMI_DAILY_SIGNUP_LIMIT=20    # 每天最多新增 20 个账号（UTC 0 点重置，0 = 不限）
NOMI_DAILY_CODE_LIMIT=100     # 每天最多发送 100 封验证码（约为 Brevo 免费 300 封/天的 1/3，留余量）
```

行为说明：
- **每日注册上限**：达到 `NOMI_DAILY_SIGNUP_LIMIT` 后，新邮箱发送验证码 / 自动注册会返回「今日注册名额已满，请明天再试」；**已注册老用户仍可正常收验证码登录**。
- **每日验证码上限**：当天（UTC）发送的验证码总数达到 `NOMI_DAILY_CODE_LIMIT` 后，接口返回「今日验证码发送额度已用完，请明天再试」，避免超出 Brevo 免费额度或被刷爆。
- 管理后台 `/admin` 的统计卡片会显示「今日注册 / 上限」「今日验证码 / 上限」，方便随时观察当天用量；需要临时调高/调低只需改 `.env` 后重启服务。
- 配合应用层 IP 限流（每 IP 6 次/分钟、30 次/小时发验证码）与 Cloudflare Rate Limiting，可同时控制成本和攻击面。

---

## 10. 软件介绍页（根路径 `/`）

服务端内置了 `GET /` 产品介绍页（纯静态 HTML，无脚本、无表单、无外部资源）：

- 严格 CSP：`default-src 'none'; style-src 'unsafe-inline'; img-src 'self' data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`；
- 响应头：`X-Frame-Options: DENY`、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer`、`Permissions-Policy`；
- 应用层每 IP 限流 120 次/分钟；Nginx 配置见 `server/deploy/nginx-nomi.conf`（HTTPS + 认证/后台/普通接口分层限流 + 隐藏文件拦截）；
- 页面内容只需修改 `server/nomi_server.py` 中的 `LANDING_HTML`，改完重新构建并重启容器。
