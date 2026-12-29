# 更新日志

## v1.0.0 商业化修订（2026-12-29，versionCode 10000，覆盖 v1.0.0 安装包）

> 版本号保持 **1.0.0 / versionCode 10000**（`AndroidManifest.xml`、`BuildInfo.java`、`apk/build.sh` 同步），覆盖原 v1.0.0 安装包与标签。本机无 JDK / Android SDK，客户端改动仅做静态检查，APK 由 GitHub Actions 构建后需真机验收。

### 会员与支付（NOMI PRO）
- **方案与价格**：¥6.6/月（30 天）、¥60/年（365 天），价格与天数由服务端权威决定；删除旧静态微信赞赏收款码图片（`apk/res/drawable/sponsor_wechat_qr.jpg`）与旧「赞助支持」占位页，统一为「NOMI PRO」面板。
- **微信支付 API v3**：服务端 `WeChatPayProvider` 支持 H5（默认）与 Native（可选扫码页，`segno` 生成 SVG）；`POST /api/v1/pay/orders` 统一下单，`GET /pay/{orderId}` 在系统浏览器完成 H5 跳转或展示二维码，`POST /api/v1/pay/wechat/notify` 使用微信支付平台证书验签 + AES-256-GCM 解密，校验商户号 / AppID / 金额 / 币种 / 交易号唯一后幂等入账；`GET /api/v1/pay/orders/{id}` 在 pending 时由服务端主动向微信查单补偿，超过 30 分钟置为 `closed`。
- **服务端权威 PRO**：`users.pro_until` 为唯一权威字段，`proActive = pro_until > now`，购买按 `max(now, 当前到期) + 天数` 顺延并写入 `pro_grants` 发放记录；`public_user` 返回 `proActive / proUntil / proPlan / proSource`。客户端 `MeTab.isProActive` 只读登录账号的服务端缓存，移除本机 `pro_until`、`addProDays`、本机 7 天体验与本机兑换（删除 `RedeemCodes.java`），本地无法伪造 PRO。
- **兑换码**：`POST /api/v1/pay/redeem` 由服务端校验哈希、每人每码一次、总次数上限、停用与过期；后台生成 16 位分组码，明文仅创建时返回一次。
- **开发模拟支付**：`NOMI_PAY_MOCK=1` 必须同时 `NOMI_DEV_MODE=1`（否则启动报错），`POST /api/v1/pay/mock/{orderId}` 走同一入账函数；生产严禁开启。
- **依赖**：新增 `server/requirements.txt`（`cryptography==43.0.3`、`segno==1.6.1`），`server/Dockerfile` 构建时安装并准备 `/secrets`；`server/docker-compose.yml` 增加微信支付证书只读挂载示例；`.env.example` 补充设备数与微信支付全部变量。

### PRO 锁定与卖惨风弹窗
- **锁定范围**：AI 创作歌曲 / AI 哄睡音乐（`AiMusicSheet`、`AiMusicActivity` 拦截并展示锁定页）、诺眠专属 TTS 声线云深 / 景行 / 清风 / 墨言（`PlaybackSheets`）、账号云同步与 WebDAV / 自定义 HTTP 第三方云盘（`MeTab.showSync` 选择 / 保存 / 同步全拦截并保留 `SyncClient` 门控）；基础阅读、听书、基础声线、书签等保持免费。
- **文案**：`MeTab.showProLockDialog` / `showProSheet` 采用开发者卖惨但不道德绑架的语气 + emoji，明确「不赞助也能用基础功能、量力而行」，提供 ¥60/年、¥6.6/月微信支付按钮与兑换码入口；点击后跳转系统浏览器、每 2 秒轮询订单最多 3 分钟，到账后刷新界面。

### 登录、设备与用户画像
- **仅验证码登录**：客户端移除密码登录、注册密码、修改密码、忘记密码全部入口；服务端删除 `/auth/register`、`/auth/login`、`/account/password`、`/auth/password/reset`，`PURPOSES` 仅保留 `login`、`change_email`、`delete`，注销账号只需验证码。
- **设备限制**：每个账号最多同时登录 3 台设备（`NOMI_MAX_DEVICES`，0 不限）；客户端持久随机 `device_id` 并发送 `X-Device-Id / X-Device-Name / X-Device-Platform / X-Client-Version`；超限登录返回 `403 device_limit`；新增 `GET /api/v1/account/devices`、`DELETE /api/v1/account/devices`（不能移除当前设备），「账号管理 → 登录设备」可查看并移除旧设备。
- **内容偏好画像**：`GET/POST /api/v1/account/portrait`，仅允许 `genres / themes / moods / listenTimes`（最多 16 项、单项 ≤24 字）、`occupation / feedback / aiVoicePref`（≤200 字）与 `allowRecommendations / allowAnonymousAnalytics` 开关；数据存 `users.portrait_json`，只用于 AI 推荐与改进服务，不收集书籍正文、书签内容或界面素材；「账号管理 → 内容偏好」可视化编辑。

### 运营后台 `/admin`
- 全新深色玻璃风界面（概览 / 用户 / 订单 / 兑换码四标签页）：运营统计（用户、PRO 用户、已支付订单与收入、待支付、设备数、兑换码、画像人数、7 天内到期、今日额度用量等）；用户搜索与详情（PRO 状态 / 生效与到期时间 / 方案 / 来源、订单、`pro_grants` 发放记录、画像、设备、同步概况与完整 JSON）；补发 / 撤销 PRO、禁用 / 恢复、移除设备、删除用户；订单按状态与关键字检索；兑换码生成 / 停用 / 删除。

### 文档与其他
- 更新 `LegalDocs`（用户协议 / 隐私政策 / 用户说明）：NOMI PRO 付费与微信支付、不自动续费、退款原则、兑换码规则；支付与会员信息、登录设备信息、内容偏好画像的收集范围；社区发布外链元数据方案说明。
- 更新 `docs/account-sync-api.md`（全面改写为新接口契约）、`server/README.md`、`server/ADMIN_GUIDE.md`（微信支付商户配置与验证闭环）、官网介绍页 `LANDING_HTML`、`README.md`、`TRADEMARK.md`（移除收款码表述，改为官方支付渠道标识）。
- 服务端测试重写为 29 项并全部通过：`python -m unittest discover -s server/tests -v`（含微信回调验签 / 解密测试，未安装 `cryptography` 时跳过）。
- **社区 / 个人上传**：方向为轻量外链元数据（服务器只存标题 / 简介 / 标签 / 外链，文件由用户自有云盘承载；免费服务器不适合托管 200MB 文件），本轮未实现，后续单独迭代。

---

## v1.0.0 正式版（2026-12-28，versionCode 10000）

> 诺眠（NOMI）首个正式版。本地优先的阅读 / 听书 / 音乐播放，邮箱验证码账号体系、云同步与三方云盘接口、AI 角色与语气表演、离线中文语音、发现页多免费来源、AI 识谱简谱 + 五线谱可视化、资产页真实封面、歌词联网匹配与偏移、法律文档与运营管理后台。以下 PRO / 赞助相关描述为当时实现，已在 2026-12-29 商业化修订中替换为服务端权威的微信支付会员。

### 法律文档与合规
- 重写《用户协议》《隐私政策》《用户说明与免责声明》（`LegalDocs`）：明确本应用为开源工具、不生产 / 不存储 / 不主动传播内容；书籍 / 音乐 / 歌词来自古腾堡、维基文库、Openverse、维基共享资源、LRCLIB 等第三方公开免费来源；用户导入 / 上传 / 发布内容须拥有合法权利并独立承担责任；AI 生成结果仅供参考、不构成专业建议；听力保护与非医疗声明；隐私政策涵盖本机数据、账号数据、云同步数据、第三方请求、权限与用户权利。

### 账号与云同步
- 登录 / 注册统一为邮箱验证码（未注册自动注册，可选昵称）；保留游客「先随便听听」；「发现」仅登录用户可用。
- 客户端固定官方账号服务 `https://nomi-reader.duckdns.org`（DuckDNS + Let's Encrypt），不可修改、令牌不重定向第三方。
- 账号云同步（进度 / 书签 / 历史 / 偏好 JSON）与 WebDAV / 自定义 HTTP、本机备份导入导出。

### 阅读 / 朗读 / 音乐与 AI
- 播放页朗读 / 音乐双页切换；朗读页整章文字可拖动、轻点进入全屏看书朗读；音乐页歌词同步、偏移、编辑；AI 音乐面板含本机识谱 / 改编与 AI 创作歌曲 / 哄睡音乐入口。
- 离线神经网络语音「诺眠离线语音」：Kokoro-82M-v1.1-zh 多语言 int8 模型（24 kHz，中英混读，8 个中文音色：知夏 / 温言 / 书瑶 / 清歌 / 云深 / 景行 / 清风 / 墨言）；语速 0.25×–4.00×、音调 0.30–3.00。
- 发现页并行检索古腾堡计划、维基文库、Openverse、维基共享资源；书籍下载真实封面；AI 识谱输出简谱 + 五线谱；音乐改编支持 8 种乐器；LRC 歌词联网匹配与偏移；声音保护与平衡音量。

### 运营管理后台与服务端
- 内置 `/admin` 运营后台（`NOMI_ADMIN_TOKEN` 令牌登录）；Docker Compose、Nginx、Certbot、每日 SQLite 备份与自动安全更新等运行保障；根路径纯静态产品介绍页（严格 CSP、无 JS / 表单 / 外链资源）。
