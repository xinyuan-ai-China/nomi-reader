# 诺眠账号服务与运营管理后台 · 部署运营指南（v1.0.0）

本指南用于把 `server/nomi_server.py`（Python 3.12 标准库；仅微信支付需要 `cryptography`，Native 扫码页另需 `segno`）正式部署到一台公网服务器，
提供**邮箱验证码登录 / 自动注册、登录设备限制、内容偏好画像、NOMI PRO（微信支付 / 兑换码 / 后台补发；个人收款码人工核验默认暂停）、云同步、运营管理后台 `/admin`**。当前没有个体工商户资质，且个人静态收款码用于远程会员收款存在被举报、风控限制收款甚至封号的风险，因此**线上默认暂停个人收款码赞助（`NOMI_SPONSOR_QR_ENABLED=0`）**，线上暂时不能在线开通 PRO，已有兑换码仍可用。原「个人收款码 + 8 位专属备注码 + 管理员人工核对」流程与后台「赞助核验」页仍保留，仅在明确了解风险并显式设置 `NOMI_SPONSOR_QR_ENABLED=1` 时启用；微信支付保留待办好商户号后启用。
App 客户端内置官方地址 `https://nomi-reader.duckdns.org`，用户无需也不能填写服务地址；如更换域名需同步修改客户端 `AccountStore.DEFAULT_SERVER_URL` 与 `server/nomi_server.py` 中的默认回调 / 支付链接。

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

# 2) 生成管理员令牌，并填写 SMTP / 微信支付变量
cp .env.example .env
python3 -c "import secrets;print(secrets.token_urlsafe(32))"   # 把输出填入 NOMI_ADMIN_TOKEN
nano .env
# 微信支付证书：放到宿主机 /opt/nomi-secrets（chmod 600），
# 并在 docker-compose.yml 的 nomi-server.volumes 中加入 "/opt/nomi-secrets:/secrets:ro"，
# 再把 .env 中 NOMI_WECHAT_PRIVATE_KEY_PATH / NOMI_WECHAT_PLATFORM_CERT_PATH 指向 /secrets/... 下的文件

# 3) 启动（首次构建会 pip install cryptography / segno）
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
2. **概览 / 统计卡片**：用户总数、近 7 天新增、活跃会话、已同步用户、PRO 用户数（含 7 天内到期 / 已过期人数）、已支付订单数与收入（含近 7 天）、待支付订单、设备数、兑换码数量与累计兑换次数 / 已兑换人数、**赞助核验（待核对数 · 累计通过笔数）**、已填写画像人数、**已收集行为人数与文本体积**、今日注册 / 验证码用量与上限、主题偏好分布等。
3. **用户列表**：按邮箱 / 昵称 / 用户 ID 搜索；顶部汇总 chips 显示「全部用户 / PRO 生效中 / 7 天内到期 / 已过期 / 从未开通」人数，点击即可筛选（也可用「全部会员状态」下拉框）。列表显示 PRO 状态、**剩余天数**与到期时间、付费金额、设备 / 会话、注册时间等；已兑换过会员码但已过期的用户会显示「已过期」并保留到期时间。
4. **用户详情**：
   - 账号资料与状态、PRO 生效状态 / 到期时间 / **剩余时长** / 方案 / 来源；
   - **兑换码兑换记录**（`redeem_redemptions`：兑换时间、兑换码尾号 / ID、增加天数、发放后到期、备注），用于核对某位用户是否已兑换、何时到期；
   - **订单记录**（订单号、方案、金额、状态、微信交易号、创建 / 支付时间）；
   - **PRO 发放记录**（`pro_grants`：对应订单、个人收款码赞助 `sponsor_qr`、兑换码或管理员补发，天数与备注）；
   - **内容偏好画像**（类型、主题、情绪、常听时段、职业、声线偏好、反馈与两个开关）；
   - 登录设备（设备名、平台、最近活跃时间、是否当前设备）；同步概况 / 偏好 `prefs` 与完整同步 JSON；
   - **用户行为数据（收藏 / 点赞 / 评论）**：App 仅在用户已登录时自动采集其本机收藏、点赞（评论 / 集锦）、评论、评分与集锦，以 JSON 文本保存（`user_activity.data`，上限 256 KiB）；详情内展示收藏 / 评论 / 点赞 / 评分 / 集锦数量、最近收集时间、文本体积，并可展开查看原始 JSON。未登录用户不会采集或上报。
5. **补发 / 撤销 PRO**：用户详情内可直接输入天数补发（从 `max(now, 当前到期)` 顺延并写发放记录）或一键撤销（`pro_until` 置为当前时间，立即失效）。PRO 状态与权益均由服务端实时判定：撤销 / 到期后，该用户下一次 `GET /api/v1/auth/me` 立即返回 `proActive: false`，云同步接口 `GET/PUT /api/v1/sync` 立即返回 `403 pro_required`；补发 / 兑换 / 支付入账后下一次请求立即放行。
6. **禁用 / 恢复账号**：禁用后该用户所有登录会话立即失效，后续验证码发送、验证码登录、鉴权接口均返回 403「账号已被禁用，请联系管理员」；恢复后可正常登录。
7. **移除设备**：在用户详情或设备列表移除某台设备，会吊销该设备会话并释放一个设备名额；当前设备被移除后需重新验证码登录。
8. **订单页**：按状态（pending / paid / closed）与订单号 / 用户 ID / 邮箱查看所有订单及收入汇总。
9. **赞助核验页（个人收款码）**：默认筛选「待核对」，可按备注码 / 用户 ID / 邮箱 / 昵称 / 付款提示搜索，也可切换未提交付款 / 已通过 / 已拒绝 / 用户取消。每行显示备注码、用户、方案与金额 / 天数、付款人提示与用户备注、状态、提交时间。核对微信收款记录一致后点「通过并发 PRO」，系统立即自动发放对应天数；核对不到则点「拒绝」并填写原因（会显示给用户，选填）。操作 SOP 见 11.6。
10. **兑换码页**：
    - **生成**：生成 16 位分组兑换码（指定天数、数量、每码最大使用次数、有效天数、备注），明文只在创建成功后显示，服务端仅保存哈希。生成结果逐个列出，支持逐个复制 / 一键复制全部；本浏览器 localStorage 会保留最近 20 批生成记录（仅在当前浏览器，可在页面内清空）。表单校验天数 1–3650、数量 1–50、每码次数 1–1000。
    - **使用情况**：兑换码列表每行显示状态（可用 / 部分使用 / 已用完 / 已过期 / 已停用）、已用 / 上限与剩余次数、**使用人**（昵称、邮箱、用户 ID）、最近使用时间，展开「兑换明细」可看每次兑换的时间 / 天数 / 发放后到期 / 该用户当前是否会员；支持按状态筛选，以及按兑换码 ID / 尾号 / 备注 / 使用人邮箱 / 昵称 / 用户 ID 搜索。
    - **会员兑换记录明细**：页面底部独立表格列出最近 200 条兑换记录（兑换时间、兑换码、使用人、增加天数、发放后到期、当前会员状态 / 到期时间、备注），点击行可打开用户详情；搜索框也会同时过滤此表。
    - **校验并修复兑换记录**：点击后服务端重算每个兑换码的 `used_count`，对存在兑换记录但缺少 `pro_grants` 发放记录的用户按原兑换时间补发对应天数 PRO，并回填兑换记录的天数 / 发放后到期；操作幂等，可反复执行。服务每次启动时也会自动执行一次同样的自检修复（结果写入日志）。兑换成功后服务端按新的 `pro_until` 实时判定 PRO，用户无需等待或手动刷新即可使用云同步（`/api/v1/sync` 由服务端校验）。
    - 兑换码可停用 / 启用 / 删除；停用或删除兑换码不会回收已发放的 PRO；删除用户时会同步回退其占用兑换码的已用次数。
11. **删除用户**：永久删除该用户账号、全部会话、设备、订单 / 赞助记录 / 权益记录、兑换记录、云同步数据、行为采集文本（`user_activity`）与验证码记录，不可恢复；如该用户有违法/侵权内容投诉，请先保存必要证据。

管理 API（均需请求头 `X-Admin-Token: <NOMI_ADMIN_TOKEN>`，或 `Authorization: Bearer <token>`；每次请求均计入限流，令牌错误 10 次 / 10 分钟封禁）：

| 方法与路径 | 作用 |
| --- | --- |
| `GET /api/v1/admin/stats` | 运营统计 |
| `GET /api/v1/admin/users?q=&pro=&limit=50&offset=0` | 用户列表 / 搜索；`pro=active\|expiring\|expired\|never` 按会员状态筛选，返回 `proSummary` 汇总与每位用户的 `proRemainingDays` / `proExpired` |
| `GET /api/v1/admin/users/<id>` | 用户详情 + 订单 + PRO 发放记录 + 兑换码兑换记录（`redeemRedemptions`）+ 画像 + 设备 + 同步数据 + 行为采集文本（`activity` / `activitySummary` / `activityUpdatedAt` / `activityBytes`） |
| `POST /api/v1/admin/users/<id>/disable` | body `{"disabled":true/false}` 禁用 / 恢复 |
| `POST /api/v1/admin/users/<id>/pro` | body `{"action":"grant","days":30,"note":"活动赠送"}` 或 `{"action":"revoke"}` |
| `DELETE /api/v1/admin/users/<id>/devices/<deviceId>` | 移除该用户某台设备并吊销其会话 |
| `DELETE /api/v1/admin/users/<id>` | 删除用户及全部云端数据 |
| `GET /api/v1/admin/orders?status=&q=&limit=50&offset=0` | 订单列表 / 搜索 |
| `GET /api/v1/admin/sponsor-claims?status=&q=&limit=50&offset=0` | 个人收款码赞助记录列表 / 搜索（待核对优先排序） |
| `POST /api/v1/admin/sponsor-claims/<claimId>/approve` | body `{"note":"已核对收款"}` 通过并自动发放 PRO（重复通过幂等，不重复发放） |
| `POST /api/v1/admin/sponsor-claims/<claimId>/reject` | body `{"note":"未核对到对应款项"}` 拒绝（不发放，`note` 展示给用户），拒绝后不可再通过 |
| `GET /api/v1/admin/redeem-codes?q=&status=` | 兑换码列表（脱敏，不含明文）；返回派生状态 `status`（available / partial / used / expired / disabled）、`remainingUses`、`lastUsedAt`、每个码的 `redemptions` 使用明细、全局最近 200 条 `redemptions`、`summary` 汇总；`status` 可按状态筛选，`q` 可搜索 ID / 尾号 / 备注 / 使用人邮箱、昵称、用户 ID |
| `POST /api/v1/admin/redeem-codes` | body `{"days":30,"count":1,"maxUses":1,"expiresAt":1799999999000,"note":"活动"}` 生成兑换码（明文仅返回一次，`codes` 为明文列表、`ids` 为对应兑换码 ID）。`expiresAt` 为必填的毫秒时间戳且必须晚于当前时间，**不支持永久兑换码**（缺失 / `0` / 已过期 / 非整数一律返回 `400 invalid_expires`） |
| `POST /api/v1/admin/redeem-codes/reconcile` | 校验并修复兑换记录：重算 `used_count`、为缺失发放记录的兑换补发 PRO、回填兑换记录天数 / 到期、把历史永久码（`expires_at <= 0`）置为当前时间失效；幂等 |
| `POST /api/v1/admin/redeem-codes/<id>/disable` | body `{"disabled":true/false}` 停用 / 启用 |
| `DELETE /api/v1/admin/redeem-codes/<id>` | 删除兑换码 |

---

## 6. 客户端登录与云同步验证

1. 安装 v1.0.0 APK，在登录页或「我的 → 账号」点击「邮箱验证码登录 / 注册」；App 已固定官方地址 `https://nomi-reader.duckdns.org`，无需填写。
2. 输入邮箱 → 点「发送邮箱验证码」→ 查收 6 位验证码 → 输入验证码（可选昵称）→「验证码登录 / 注册」。
3. 首次验证的邮箱自动注册并登录；再次登录同一邮箱直接登录。同一账号最多同时登录 3 台设备（`NOMI_MAX_DEVICES`），超限需在「账号管理 → 登录设备」移除旧设备。
4. 支付 / 赞助验证：
   - **在线开通（当前默认暂停）**：当前线上不配置微信支付且 `NOMI_SPONSOR_QR_ENABLED=0`，在「我的 → NOMI PRO」选择方案只会提示「在线开通暂未开放：微信支付商户还在办理中；已有兑换码仍可使用」，不会展示收款码。如显式开启 `NOMI_SPONSOR_QR_ENABLED=1`，则按 11.6 的个人收款码 + 8 位备注码 + 人工核对流程验收（发放记录来源 `sponsor_qr`）。
   - **模拟支付（仅开发环境，服务端需 `NOMI_DEV_MODE=1` + `NOMI_PAY_MOCK=1`）**：选择方案后客户端调用 mock 支付并走服务端同一入账函数，刷新后 PRO 卡显示剩余天数与到期时间。
   - **真实微信支付**：配置 `NOMI_WECHAT_*` 后走系统浏览器付款（见第 11 节）。
5. 开启 PRO 后到「我的 → 同步与备份」选择「账号云同步」，同步后后台 `/admin` 即可看到该用户的同步概况与偏好信息。云同步是服务端强制校验的 PRO 权益：未开通、已过期或被撤销时，即使直接请求 `GET/PUT /api/v1/sync` 也返回 `403 pro_required`；兑换 / 补发后服务端下一次请求立即放行。
6. 「账号管理 → 内容偏好」可填写画像标签与两个开关，保存后在后台用户详情可见；「登录设备」可查看并移除其他设备。
7. **行为自动采集（仅已登录用户）**：App 在验证码登录成功后立即采集本机的收藏、点赞（评论 / 集锦）、评论、评分与集锦，以 JSON 文本通过 `PUT /api/v1/account/activity` 上报（需 Bearer 会话；未登录不可访问，也不会采集/上报）；之后本地收藏 / 点赞 / 评论等变化会合并防抖（约 2.5 秒，最多 20 秒一次，内容未变则跳过）再次上报，App 启动时也会补报未同步的变化。服务端保存在 SQLite `user_activity(user_id PK, data TEXT, updated_at)`，单用户上限 256 KiB 文本。退出登录后停止采集；重新登录同一账号会继续采集当前本机数据；删除账号 / 后台删除用户会同步删除该文本。`GET /api/v1/account/activity` 返回 `{ok, data, updatedAt}`（无数据时 `data` 为 `null`）。

---

## 7. 日常运维与安全

- **备份**（每天至少一次，SQLite 需用在线备份避免 WAL 不一致）：
  ```bash
  sqlite3 /var/lib/nomi/nomi.db ".backup '/var/backups/nomi-$(date +%F).db'"
  ```
- **查看日志**：`docker compose logs -f nomi-server` 或 `journalctl -u nomi -f`；生产环境 `NOMI_DEV_MODE=0`，切勿把验证码打印到日志。
- **更新服务端**：备份数据库 → 拉取新代码 → `docker compose up -d --build` 或重启 systemd 服务。
- **兑换码不可永久**：后台生成兑换码时「有效天数」为必填（1–3650 天），创建接口必须携带未来的 `expiresAt`；旧版本留下的永久兑换码（`expires_at <= 0`）会按已过期处理且不可兑换，并在服务启动 / 执行自检时置为当前时间失效。
- **兑换记录启动自检**：服务启动时会自动执行 `reconcile_redeem_records()`（重算兑换码已用次数、为缺失 `pro_grants` 的兑换记录补发 PRO、回填兑换记录天数 / 发放后到期、把历史永久兑换码置为当前时间失效）。若有修复，日志会输出「兑换记录自检修复：补发 N 条会员权益，校正 M 个兑换码使用次数，失效 K 个历史永久兑换码」；也可在后台「兑换码」页点击「校验并修复兑换记录」手动触发（幂等）。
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
  - 验证码登录：每 IP 40 次/10 分钟（密码登录已移除）；
  - 管理后台：每 IP 180 次/分钟，管理员令牌错误 10 次/10 分钟即暂时封禁并返回 429。
- **Nginx 限速**（见 `server/deploy/nginx-nomi.conf`）：`limit_req` 对 `/api/v1/auth/` 30 次/分钟、`/admin` 20 次/分钟、普通接口 10 次/秒；`limit_conn` 每 IP 并发 20；请求体上限 3MB；隐藏文件 / `.db` / `.sqlite` / `.env` / `.bak` 拒绝访问。
- **安全响应头**：HSTS、`X-Frame-Options: DENY`、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer`、`Permissions-Policy`，管理后台带严格 CSP。
- **连接防护**：请求处理线程 15 秒超时，防慢速连接占用；管理后台与 API 均 `Cache-Control: no-store`。
- **密钥安全**：`NOMI_ADMIN_TOKEN` 用 32 位以上随机串并定期更换；不要把 `.env`、`server/data/` 数据库与备份提交 Git；`NOMI_DEV_MODE=0`。
- **系统层**：Ubuntu/Debian 开启 `unattended-upgrades` 自动安全更新；安装 `fail2ban` 监控 SSH / Nginx 429/401 日志；禁止 root 密码 SSH 登录；Docker 容器以非 root 用户运行（Dockerfile 已配置 uid 10001）。
- **数据与备份**：每天用 `sqlite3 /var/lib/nomi/nomi.db ".backup '/var/backups/nomi-$(date +%F).db'"` 备份并复制到异地（如 Cloudflare R2 / Backblaze B2 免费额度或本地）；定期检查磁盘与日志。
- **SMTP 保护**：使用独立发件账号 / 应用专用密码，控制发信频率，避免账号被盗用群发；SMTP 凭据只放在服务端环境变量中。
- **客户端侧**：登录 / 注册仅走邮箱验证码，客户端不保存密码；PRO 是否有效只由服务端按 `users.pro_until > now` 判定，客户端以 `GET /api/v1/auth/me` 返回的 `proActive` 为准（不再用设备本地时钟比较 `proUntil`），使用云同步 / 会员页等重点权益前实时向服务端确认；云端同步读写在服务端强制校验 `pro_required`，客户端无法伪造 PRO；管理员令牌只保存在管理后台浏览器 localStorage，建议在可信设备使用并及时退出。
- **支付密钥安全**：`NOMI_WECHAT_API_V3_KEY` 与商户私钥只放在服务器 `.env` / `/opt/nomi-secrets`（权限 600），不要提交 Git 或发到聊天工具；`/secrets` 以只读方式挂载进容器。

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
NOMI_SMTP_FROM_NAME=NOMI（诺眠）官方
NOMI_SMTP_SSL=0
NOMI_SMTP_STARTTLS=1
```

4. 重启：`docker compose up -d --build`；后台日志应显示 `mailConfigured=True`。
5. **发件人显示名与隐私**：服务会把 `From` 写成「NOMI（诺眠）官方 <发件邮箱>」，收件箱默认显示官方名称而不是邮箱用户名；可用 `NOMI_SMTP_FROM_NAME` 自定义，或直接把 `NOMI_SMTP_FROM` 写成 `显示名 <邮箱>`。仅改显示名不会隐藏邮箱地址本身，也不会去掉部分邮箱（QQ / Gmail 等）因发件域不匹配显示的「代发」标记；要彻底隐藏地址并去掉「代发」，需在 Brevo 的 **Senders, Domains & Dedicated IPs → Domains** 验证自有域名并配置 SPF / DKIM / DMARC，再把 `NOMI_SMTP_FROM` 改为该域名下的发件地址（如 `noreply@你的域名`）。使用 Brevo 共享的 `brevosend.com` 地址无法去掉地址与「代发」标记。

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

---

## 11. 微信支付配置与验证（NOMI PRO，待启用）

### 11.1 商户侧准备
1. 注册微信支付商户号（企业 / 个体工商户），获取 **商户号 mchid**；在微信开放平台 / 公众号获取 **AppID**（与商户号绑定）。
2. 商户平台 → 产品中心：开通 **H5 支付**（默认）或 **Native 支付**；H5 支付需在「开发配置 → H5 支付域名」添加 `nomi-reader.duckdns.org`。
3. 商户平台 → 账户中心 → API 安全：设置 **APIv3 密钥**（32 位）；申请 **商户 API 证书**，保存 `apiclient_key.pem` 与证书序列号。
4. 获取 **微信支付平台证书**（或微信支付公钥证书）PEM；记录其序列号（留空时服务端从证书读取）。证书会轮换，过期前请更新并重启。

### 11.2 服务端配置
```env
NOMI_WECHAT_MCHID=商户号
NOMI_WECHAT_APPID=wx...
NOMI_WECHAT_API_V3_KEY=32位APIv3密钥
NOMI_WECHAT_MERCHANT_SERIAL=商户证书序列号
NOMI_WECHAT_PRIVATE_KEY_PATH=/secrets/apiclient_key.pem
NOMI_WECHAT_PLATFORM_CERT_PATH=/secrets/wechatpay_platform.pem
NOMI_WECHAT_PLATFORM_SERIAL=
NOMI_WECHAT_NOTIFY_URL=https://nomi-reader.duckdns.org/api/v1/pay/wechat/notify
NOMI_WECHAT_PAY_MODE=h5
NOMI_PAY_MOCK=0
```
- `server/docker-compose.yml` 挂载 `/opt/nomi-secrets:/secrets:ro`；宿主机 `chmod 600` 密钥文件，`docker compose up -d --build` 后 `GET https://nomi-reader.duckdns.org/api/v1/health` 应含 `"wechatPay": true, "payConfigured": true`。
- 微信商户平台 → 开发配置 → 支付回调 / 通知地址填写与 `NOMI_WECHAT_NOTIFY_URL` 一致的 URL（公网 HTTPS、无查询参数）。
- `NOMI_WECHAT_PAY_MODE=native` 时客户端打开 `/pay/{orderId}` 会看到二维码页，需要 `segno`（已写入 `requirements.txt`，Docker 构建时自动安装）。

### 11.3 验证闭环
1. 手机 App 用测试账号登录（同一账号最多 3 台设备）。
2. 「我的 → NOMI PRO」点 ¥6.6/月 或 ¥60/年，App 创建订单后打开系统浏览器到 `https://nomi-reader.duckdns.org/pay/<orderId>`，完成微信支付。
3. 微信回调到达 `/api/v1/pay/wechat/notify` 后服务端验签、解密、校验金额并顺延 `pro_until`；即使回调延迟，App 轮询 `GET /api/v1/pay/orders/<orderId>` 时服务端也会主动查单补偿。
4. 支付成功后 App 提示到账，PRO 卡显示剩余天数与到期日；后台 `/admin` 用户详情可见订单、PRO 到期时间与 `pro_grants` 记录。
5. 未收到回调时先看 `docker compose logs nomi-server` 中的验签失败 / 金额不符日志，再核对平台证书、APIv3 密钥、回调地址与商户平台配置。

### 11.4 兑换码与人工补发
- 后台「兑换码」页生成 16 位分组码（如 `ABCD-EFGH-IJKL-MNOP`），明文只显示一次，请立即复制发放；用户在同名入口（「NOMI PRO → 我有会员兑换码」）兑换。
- 用户反馈已付款但未到账：先查后台订单状态与微信交易号；确认已收款后可在用户详情按天数补发 PRO 或撤销。
- 退款 / 争议：在微信支付商户平台处理退款后，在后台用户详情撤销对应 PRO 天数（当前版本不自动回滚，需人工核对）。

### 11.5 常见问题
- **H5 支付报错**：确认在手机浏览器打开、H5 域名已配置、AppID 与商户号已绑定；`NOMI_WECHAT_PAY_MODE=native` 不依赖 H5 域名但需要扫码。
- **回调验签失败**：平台证书不正确或已轮换、`Wechatpay-Serial` 与配置不一致；更新证书并重启容器。
- **开发环境测试**：`NOMI_DEV_MODE=1` + `NOMI_PAY_MOCK=1` 时订单返回 `mock: true`，App 自动调用 `/api/v1/pay/mock/<orderId>`，不打开浏览器；生产严禁开启。

### 11.6 个人收款码赞助与人工核对 SOP（默认暂停；仅 `NOMI_SPONSOR_QR_ENABLED=1` 时启用）

> **默认暂停说明**：`NOMI_SPONSOR_QR_ENABLED=0`（未设置也按 0 处理）时，`GET /sponsor-qr.jpg` 返回 404 `sponsor_disabled`，`POST /api/v1/pay/sponsor-claims` 与 `submit` 返回 403 `sponsor_disabled`，`GET /api/v1/pay/sponsor` 返回 `enabled=false`、`qrUrl=""`；App / 官网不展示收款码。原因是个人静态收款码用于远程会员收款存在被举报后触发风控、限制收款甚至封号的风险，也不符合个人静态码原则上不用于远程经营收款的要求。建议等个体工商户 + 微信支付商户号办下来后走官方支付；确需临时启用再在 `server/.env` 设置 `NOMI_SPONSOR_QR_ENABLED=1` 并自担风险。
>
> 为什么不自动到账：微信个人收款码没有商户回调，服务端拿不到逐笔到账通知，只能靠「付款备注中的专属备注码 + 人工比对收款记录」识别。PRO 权益仍由 `users.pro_until` 唯一决定，管理员点通过后由服务端自动发放，不需要手工改到期时间。

**收款码放置与替换（仅启用时）**
1. 仓库已删除真实个人收款码，不再附带 `server/static/sponsor_wechat_qr.jpg`。`enabled` 需要同时满足 `NOMI_SPONSOR_QR_ENABLED=1` **且**服务器本地存在 `server/static/sponsor_wechat_qr.jpg`；缺文件时 `GET /sponsor-qr.jpg` 返回 404、`enabled=false`。**请勿把真实收款码提交到公开仓库**（旧历史 / 旧 Release APK 中曾包含的旧码建议在微信侧重置 / 更换使其失效）。
2. 确需临时启用时：在服务器本地把收款码保存为 JPEG 放到 `server/static/sponsor_wechat_qr.jpg`（不要超过客户端 2 MB 下载上限），在 `server/.env` 设 `NOMI_SPONSOR_QR_ENABLED=1`，再 `docker compose up -d --build` 重建容器（`Dockerfile` 的 `COPY server/ /app/server/` 会带入 `server/static/`）。新版 App 内置的 `apk/res/drawable/sponsor_wechat_qr.jpg` 已是「在线开通暂未开放」中性占位图，不再包含真实收款码。
3. 启用时自检：`server/.env` 中 `NOMI_SPONSOR_QR_ENABLED=1` 且重建容器后，`curl -s https://nomi-reader.duckdns.org/api/v1/pay/sponsor` 中 `"enabled": true`，且 `curl -sI https://nomi-reader.duckdns.org/sponsor-qr.jpg` 返回 `200 image/jpeg`。默认暂停状态下前者应为 `"enabled": false`、后者应为 `404`。

**一条赞助的完整生命周期**

| 状态 | 含义 | 可执行操作 |
| --- | --- | --- |
| `created` | 用户在 App 选好方案，服务端已生成 `claimId` 与唯一备注码 `NMXXXXXX`，尚未声明付款 | 用户付款后「提交核对」→ `pending`；用户可「取消」→ `canceled` |
| `pending` | 用户已点「我已付款」并提交（可选付款人提示），等待作者核对 | 管理员「通过」→ `approved` 自动发 PRO；管理员「拒绝」→ `rejected`；用户可取消 → `canceled`；用户重复提交只会补充非空提示 |
| `approved` | 管理员已核对到账并发放 PRO（`pro_grants.source="sponsor_qr"`，`order_id=claimId`） | 终态；重复点通过幂等，不重复发放。如需撤回，到「用户与 PRO」撤销 PRO 或补发调整 |
| `rejected` | 管理员未核对到款项并拒绝（`adminNote` 展示给用户） | 终态；不可再通过（API 返回 409 `claim_not_pending`）；用户重新发起新 claim |
| `canceled` | 用户在 `created` / `pending` 时主动取消 | 终态；不发放任何权益；用户可重新选择方案发起新 claim |

**每日核对步骤（建议固定时段，如每天 1–2 次）**
1. 打开手机微信 → 我 → 服务 → 钱包 → 账单，筛选「二维码收款」或查看当日收款记录；也可在「微信收款商业版 / 收款小账本」查看带备注的收款明细。
2. 打开 `/admin` →「赞助核验」，默认只显示「待核对」；优先逐条核对「金额 + 备注码 + 时间」，姓名 / 昵称提示仅作辅助（用户选填，可能为空或与微信昵称不一致）。
3. 三项对得上：点「通过并发 PRO」，确认方案与天数（月 30 天 / 年 365 天），系统立即顺延 `pro_until` 并写发放记录；可在「用户与 PRO」查看该用户到期时间。
4. 对不上：先不要通过。可能原因：用户漏填备注码、金额不对（例如选了年付却只付了月付）、付款未到账、备注码抄错。可在微信账单按金额 + 时间反查；确认无对应款项后点「拒绝」并填写原因（如「未在收款记录中找到该备注码，请核对后重新发起或邮件联系」）。拒绝不发放权益，用户端会显示该原因并可重新发起。
5. 若用户来信说「付了但忘了在 App 点提交」：在后台搜索其邮箱 / 昵称找到 `created` 记录，或让用户回到 App 点「我已付款」；不要在无记录时直接补发，必须核对到备注码后再通过。
6. 同一用户重复创建会返回已有 `created` / `pending` 记录（不会产生多个备注码）；若用户想换方案（月↔年），请其先在 App 点「取消这次赞助」或由管理员拒绝旧记录，再重新选择方案——**切忌用旧备注码按新方案金额通过**。
7. 已通过的记录若需撤回（如误点、重复支付退款）：当前没有自动回滚，请在「用户与 PRO」用撤销或补发调整天数，并保留微信退款 / 收款截图作为凭据。

**注意事项**
- 管理员备注（通过时填的备注）仅后台内部可见；拒绝原因会显示给用户，请使用克制、清楚的措辞。
- 用户列表接口只返回本人记录；`claimId` 与 `remarkCode` 都是随机不可枚举的，但仍不要在公开渠道贴出用户的邮箱、付款提示或备注码。
- 微信个人收款存在收款额度与风控限制，如单日笔数明显增多或收到异常投诉，请先暂停通过并核对全部待核对记录。
- 当前不支持通过个人收款码自动续费；也不支持对已 `approved` 的记录在线「撤销」，如需撤销走用户详情。
- 待办改进：可考虑为 `pending` 记录加企业微信 / 邮件通知，但当前需手动刷新后台「赞助核验」页。
