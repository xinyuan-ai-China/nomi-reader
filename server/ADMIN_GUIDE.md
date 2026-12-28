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
