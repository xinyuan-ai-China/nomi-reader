# 更新日志

## v1.1.0（2026-12-29，versionCode 11000）

> 版本号 **1.1.0 / versionCode 11000**（`AndroidManifest.xml`、`BuildInfo.java` 同步）；旧版安装包与 `v1.0.0` 标签保持不动，新 APK 由同名签名证书签发，可直接覆盖升级。

### 账号与数据隔离
- **「账号与同步」新增退出登录入口**：在「我的 → 账号与同步」的已登录账号面板与「账号管理」中都增加「退出登录」，原有个人卡片按钮保留。
- **退出即清除本机个人数据**：`AccountStore.logout` 先尽力注销服务端令牌，再调用 `purgeLocalUserData` 停止朗读 / 音乐服务并彻底清除本机用户数据——全部 SharedPreferences（书架进度、书签、历史、偏好、评论/集锦、收藏、同步配置、云盘账号与密码、AI API Key、登录会话）、`filesDir`（书架、音乐、歌单、云下载、AI 音乐、备份等）、缓存与数据库；仅保留安装级随机设备标识与解压的离线语音数据。注销账号同样清理。
- **切换账号隔离**：记录 `last_owner`，同一设备改用其他账号登录时先清除前号主全部本机数据；注销 / 切换后重启应用进程以清空内存缓存，其他账号无法查看前号主任何信息。账号云端同步数据本身按 user 隔离；客户端清理后同步配置恢复默认关闭。
- `LegalDocs` 隐私政策与用户说明同步补充退出登录 / 切换账号清除本机数据的说明。

### 歌词匹配
- **双向检索**：`LrcFinder` 同时尝试「歌名 - 歌手」与「歌手 - 歌名」两种文件名命名（并读取音频内嵌标题 / 歌手标签及其反序），对 LRCLIB 逐组查询并统一评分，补充 LRCLIB `q=` 全文兜底；网易云音乐同样按多组候选关键词与反向顺序匹配，仅接受标题 / 歌手确实命中的结果。

### 发现页封面与音乐信息
- **真实封面**：新增 `RemoteCover`（内存 LruCache + `cacheDir/remote_covers` 磁盘缓存 + 异步下载），发现页列表与资源详情页的书籍优先显示古腾堡 / Gutendex 封面并以 Open Library 标题封面兜底，失败才回退文字渐变占位图；音乐显示 iTunes 400×400 专辑图、Openverse 缩略图、Internet Archive 条目图、维基共享缩略图，无图时显示音符渐变封面。
- **更多音乐信息**：iTunes 补充歌手 / 专辑 / 流派 / 发行年份 / 原曲时长与歌曲页链接；Openverse 补充时长与标签；维基共享补充专辑与时长；Internet Archive 补充创作者与条目图；新增 `Resource.metaLine` 在发现卡片与详情页展示。书籍加入资产时保存封面也使用同一候选链。

### 第一轮五项体验修复（v1.1.0 前一提交）
- 系统朗读 / nomi_tts 多线路；书稿 AI 整理与人物识别；音乐页异步加载；发现页 7 来源并行检索（新增 Gutendex、iTunes 试听、Internet Archive，古腾堡镜像兜底）；识谱节奏调性与改编和弦回声。

### 第二轮功能
- **云盘 / NAS 导入（PRO）**：资产页新增入口，支持 WebDAV（PROPFIND）与 HTTP 目录 / JSON 索引 / 单文件直链；EPUB / TXT 直接入书库，MP3 / M4A / FLAC / WAV / OGG / AAC 入音乐库；PDF / DOCX 强制检查用户自己的 AI API，下载原始文件到 `filesDir/cloud_downloads`，本地提取文本后经 `LlmClient.chat` 分块整理为阅读版入书库；不提供云阅读，凭据只存本机。
- **音乐歌单与排序**：新增 `MusicStore`（`music_playlists.json`：全部音乐自定义顺序 + 自定义歌单），播放面板与音乐页新增歌单 chip 与「歌单与排序」入口，新增 `PlaylistActivity` 支持新建 / 重命名 / 删除歌单、添加曲目、按住 `≡` 拖动排序并持久化；播放队列按活动歌单构建，随机模式支持上一首历史回退；删除音频同步清理歌单引用。
- **息屏保活**：`PlaybackService` / `MusicService` 返回 `START_STICKY`，`onTaskRemoved` 不停播，被系统重建时按持久化进度 / 音乐状态恢复；播放 / 准备期间持 `PARTIAL_WAKE_LOCK` + Wi-Fi 锁，暂停 / 停止释放；`Ambience` MediaPlayer 设置 `setWakeMode`；`SleepTimer` 新增 `AlarmManager.setAndAllowWhileIdle` 闹钟与截止时间持久化（`SleepTimerReceiver`）；「播放设置 → 后台保活」新增「忽略电池优化」入口。
- **发现页高级搜索 + AI 增强 + 法律协议**：支持类型（公版书 / 网页文章 / 音频）、来源、仅开放授权过滤；AI 增强使用用户自备 API Key 做关键词扩展补充检索与候选内保守排序 / 推荐理由（不编造资源、不把未核实授权说成公版）；每条结果标注「开放授权 / 授权待核实」，加入资产前强制确认来源、授权与用途，未核实授权额外警示；`LegalDocs` 用户协议 / 隐私政策 / 用户说明全面更新云盘导入、PDF/Word AI 转换、发现页高级搜索与 AI 边界、授权白名单、第三方 API 费用与责任限制。
- **官网与测试**：官网 `LANDING_HTML` 更新至 v1.1.0 文案（云盘 / NAS、歌单、保活、发现页高级搜索 / AI、退出登录清除本机数据），保留赞助暂停与 CSP 脚本哈希；`test_sponsor_copy_and_pages` 增补 v1.1.0 文案断言，服务端 34 项测试全部通过。

---

## v1.0.0 商业化修订（2026-12-29，versionCode 10000，覆盖 v1.0.0 安装包）

> 版本号保持 **1.0.0 / versionCode 10000**（`AndroidManifest.xml`、`BuildInfo.java`、`apk/build.sh` 同步），覆盖原 v1.0.0 安装包与标签。本机无 JDK / Android SDK，客户端改动仅做静态检查，APK 由 GitHub Actions 构建后需真机验收。

### 个人收款码赞助默认暂停（2026-12-29 续）
- **背景**：个人静态收款码用于远程、反复的会员收款，存在被举报后触发微信风控（限制收款 / 支付功能，严重时限制账号）的风险，也不符合个人静态码原则上不用于远程经营收款的要求。为暂避风险，线上先停掉个人收款码赞助，等微信支付商户号办下来后再恢复在线开通。
- **服务端开关**：`Config` 新增 `sponsor_qr_enabled`（环境变量 `NOMI_SPONSOR_QR_ENABLED`，**默认 `false`**）。关闭时：`GET /api/v1/pay/sponsor` 返回 `enabled=false`、`qrUrl=""`、`manualReview=false` 与暂停提示；`GET /sponsor-qr.jpg` 返回 404 `sponsor_disabled`；`POST /api/v1/pay/sponsor-claims` 与 `submit` 返回 403 `sponsor_disabled`；`POST /api/v1/pay/orders` 的 `pay_not_configured` 文案去掉「可使用个人收款码」；已有兑换码、`GET /sponsor-claims` 列表与后台「赞助核验」历史记录 / 审核不受影响。测试或临时恢复时才显式设 `NOMI_SPONSOR_QR_ENABLED=1`。
- **客户端与文案**：`MeTab` 在 `pay_not_configured` 时不再自动进入收款码流程，改为提示「在线开通暂未开放：微信支付商户还在办理中；已有兑换码仍可使用」，PRO 面板说明同步改为暂停状态（旧的收款码面板代码保留，便于以后恢复）；`LegalDocs` 用户协议 / 用户说明改为当前暂停、不展示个人收款码、已有兑换码可用；官网 PRO 区与 FAQ 改为「在线开通暂未开放、个人收款码 + 8 位备注码 + 人工核对的过渡方式已暂停」，保留自愿赞助、免费范围、价格与隐私 / 许可边界等事实。
- **清理仓库内真实收款码**：公开仓库曾跟踪 `server/static/sponsor_wechat_qr.jpg` 与 `apk/res/drawable/sponsor_wechat_qr.jpg`（同一张 145,373 字节个人收款码，SHA-256 `39EB7E3C…E981A`），仅把服务端接口关掉并不能让已公开的图片消失。现删除服务端收款码文件，并把 APK 内置兜底资源替换为不含真实收款码的「在线开通暂未开放」中性占位图（720×720 JPEG）；服务端 `_sponsor_qr_available()` 因此即使误开 `NOMI_SPONSOR_QR_ENABLED=1` 也保持 `enabled=false`，除非运维自行把收款码文件放回 `server/static/`。**注意**：旧提交历史、`v1.0.0` tag 与旧 Release APK 资产中仍含旧收款码图片，需靠微信侧重置/更换收款码或后续重写历史 / 重建 APK 才能彻底处理。
- **测试与文档**：新增 `SponsorPausedTests`（默认 `enabled=false`、二维码 404、下单返回 `pay_not_configured`、创建 / 提交返回 403、列表可用、官网含暂停说明，以及开启开关但无收款码文件时仍不可用）与配置默认值断言；`SponsorClaimTests` 显式开启 `sponsor_qr_enabled=True` 并用临时测试图片替代真实收款码文件，保留原流程回归测试；服务端测试共 34 项全部通过。`.env.example`、`README.md`、`server/README.md`、`server/ADMIN_GUIDE.md`、`docs/account-sync-api.md` 同步说明暂停、仓库已移除收款码与恢复开关。

### 官网重构（2026-12-29 续）
- **主视觉修复**：官网 hero 里的手机样机封面不再用 `/icon.png` 拉伸充当书封，改为内联 SVG 夜景书封（夜空渐变、弯月、星点、山丘），`object-fit` 不再把图标拉变形；右侧两张浮动标签（离线朗读 / NOMI PRO）移到样机外沿（上方 `top:-15px` 与左下 `bottom:-15px`），不再遮挡「朗读中 · 1.0×」等界面文字。
- **核心体验改自动轮播**：6 张功能卡片由静态网格改为横向自动轮播（`#featureCarousel`），桌面显示 3 张、≤920px 显示 2 张、≤620px 显示 1 张，每 4.2 秒切换一组；带左右按钮和按可见组数动态生成的分页点；鼠标悬停 / 键盘聚焦 / 页面切到后台时暂停，`prefers-reduced-motion` 下不自动播放且关闭过渡。功能图标全部由 emoji 换成内联 SVG 线性图标，播控条符号（⏮ ▶ ⏭）也改为 SVG。
- **文案重写去 AI 味**：去掉英文 eyebrow / kicker（`Made for quiet moments`、`Core experience`、`Support & PRO`、`Privacy · Openness · Trust`、`Interface preview`）、煽情口号和 emoji，改为平实具体的开发者口吻；保留全部事实信息（本地优先、免费功能范围、PRO 内容与 ¥6.6/月 / ¥60/年方案、个人收款码 + 8 位备注码 + 人工核对、隐私收集范围、AGPL-3.0 与品牌 / 收款码授权边界、7 条 FAQ）。
- **CSP 与测试**：轮播脚本抽成 `LANDING_JS`，`LANDING_CSP` 用 `script-src 'sha256-…'` 哈希放行内联脚本并替换官网路由原来的无脚本 CSP；`LANDING_HTML` 通过 `__LANDING_JS__` 占位符注入。服务端测试在 `test_sponsor_copy_and_pages` 中原有 6 个关键词 / 不含「卖惨」断言外，新增轮播结构（6 张卡片、SVG 书封、无旧英文 kicker / emoji）与 CSP 哈希逐字节匹配断言，32 项测试全部通过。

### 赞助流程与社区收口修订（2026-12-29 续）
- **PRO 语气重写（不再卖惨）**：官网 `LANDING_HTML`、客户端 `MeTab` / `AiMusicActivity` / `AiMusicSheet` / `PlaybackSheets` 与 `LegalDocs` 统一改为温和、有温度的说法——先说明「不开 PRO，阅读、听书、书签、导入、本地音乐、离线语音等绝大部分功能照常可用，没有时间限制」，PRO 定位为「一份自愿的小小赞助 / 给作者续杯咖啡」，能解锁账号云同步、WebDAV / 自定义 HTTP、诺眠专属 TTS 声线（云深 / 景行 / 清风 / 墨言）与 AI 创作歌曲 / AI 哄睡音乐这几项有持续成本的小功能；锁定弹窗与面板按钮均可直接关闭继续免费用，量力而行。
- **个人收款码赞助（无商户资质过渡方案）**：服务端新增 `sponsor_claims` 表、`GET /api/v1/pay/sponsor`、`GET/POST /api/v1/pay/sponsor-claims`、`POST /api/v1/pay/sponsor-claims/{id}/submit|cancel`、`GET /sponsor-qr.jpg`（托管 `server/static/sponsor_wechat_qr.jpg`，可随时替换无需发版）以及后台 `GET /api/v1/admin/sponsor-claims`、`POST /api/v1/admin/sponsor-claims/{id}/approve|reject`。流程：服务端为每条赞助生成唯一 8 位备注码（`NM` + 6 位易读字符）→ 用户扫收款码并在微信转账备注中填写备注码、付款后在 App 点「我已付款」并可填付款人提示 → 状态 `pending` → 管理员在 `/admin`「赞助核验」对照微信收款记录核对后点通过 / 拒绝 → 通过时自动 `grant_pro_days` 发放对应天数（`pro_grants.source="sponsor_qr"`、`order_id=claimId`），重复通过幂等不重复发放；拒绝不发放且之后不可再通过；`created` / `pending` 可由用户取消，重复创建返回已有 active claim。金额、天数、方案完全由服务端 `PLANS` 决定，客户端不能指定金额。
- **客户端赞助面板**：`AccountStore` 新增 `SponsorClaim` 模型与 `listSponsorClaims / createSponsorClaim / submitSponsorClaim / cancelSponsorClaim / fetchSponsorQr`；`MeTab` 新增 `startSponsorClaim / showSponsorSheet / applySponsorState / submitSponsor / scheduleSponsorPoll / refreshSponsorOnce`，展示服务端收款码（失败回退内置 `R.drawable.sponsor_wechat_qr`）、金额 / 方案、专属备注码与复制按钮、付款提示输入、提交 / 刷新 / 取消按钮，并在 `pending` 时每 5 秒轮询最多 10 分钟；`startProPurchase` 捕获 `pay_not_configured` 后自动进入收款码赞助流程；核对通过后自动刷新账号资料与「我的」页。恢复 `apk/res/drawable/sponsor_wechat_qr.jpg` 作为离线兜底图。
- **管理后台 `/admin`**：新增「赞助核验」标签页（搜索、状态筛选、分页、通过并自动发 PRO / 拒绝并填备注），概览新增「赞助核验」统计卡（待核对、累计通过），`GET /api/v1/admin/stats` 增加 `pendingSponsorClaims / sponsorClaims / sponsorClaimsApproved`。
- **社区上传 / 发布清理**：删除 `PublishActivity.java`、`MyPublishActivity.java` 及 Manifest 声明；`Community.java` 移除 `Publication`、`localPublish`、发布 / 草稿 / 审核读写与本地发布搜索、导入、试听分支；`DiscoverTab` 移除「发布资源」按钮与入口；`MeTab` 移除「我的发布」；`SettingsActivity` 移除「查看我的发布与评论」；`ResourceDetailActivity` 移除 `localPublish` extra。社区定为轻量方案：服务器只存讨论 / 简介 / 标签 / 外链元数据，文件由用户自有云盘承载，不托管 200MB 文件；本轮仅完成清理与架构收口，真正的云端社区 API / UI 尚未实现。
- **法律与文档**：`LegalDocs` 将社区条款改写为轻量社区说明（不再提「个人上传 / 我的发布」），用户协议与用户说明补充个人收款码 + 专属备注码 + 人工核对流程与免费功能完整可用说明，隐私政策补充赞助记录（备注码、可选付款提示、核对备注）处理范围；同步更新 `LANDING_HTML`、`README.md`、`docs/account-sync-api.md`、`server/README.md`、`server/ADMIN_GUIDE.md`。
- **测试**：新增 `SponsorClaimTests`（收款码信息与 JPEG、方案校验、服务端金额、幂等创建、越权 404、提交 / 列表、管理员过滤、通过发放 365 天、重复通过不重复发放、`proSource=sponsor_qr`、发放记录、拒绝、取消后重建），服务端自动化测试共 32 项全部通过（含官网与后台赞助页面文案 / CSP 断言）。

### 会员与支付（NOMI PRO）——首版实现（同日，部分已被上文修订）

### 会员与支付（NOMI PRO）
- **方案与价格**：¥6.6/月（30 天）、¥60/年（365 天），价格与天数由服务端权威决定；删除旧「赞助支持」占位页，统一为「NOMI PRO」面板。旧静态微信赞赏码图片曾一度删除，现已恢复并改作个人收款码赞助的离线兜底图（服务端托管版为 `server/static/sponsor_wechat_qr.jpg`）。
- **微信支付 API v3**：服务端 `WeChatPayProvider` 支持 H5（默认）与 Native（可选扫码页，`segno` 生成 SVG）；`POST /api/v1/pay/orders` 统一下单，`GET /pay/{orderId}` 在系统浏览器完成 H5 跳转或展示二维码，`POST /api/v1/pay/wechat/notify` 使用微信支付平台证书验签 + AES-256-GCM 解密，校验商户号 / AppID / 金额 / 币种 / 交易号唯一后幂等入账；`GET /api/v1/pay/orders/{id}` 在 pending 时由服务端主动向微信查单补偿，超过 30 分钟置为 `closed`。
- **服务端权威 PRO**：`users.pro_until` 为唯一权威字段，`proActive = pro_until > now`，购买按 `max(now, 当前到期) + 天数` 顺延并写入 `pro_grants` 发放记录；`public_user` 返回 `proActive / proUntil / proPlan / proSource`。客户端 `MeTab.isProActive` 只读登录账号的服务端缓存，移除本机 `pro_until`、`addProDays`、本机 7 天体验与本机兑换（删除 `RedeemCodes.java`），本地无法伪造 PRO。
- **兑换码**：`POST /api/v1/pay/redeem` 由服务端校验哈希、每人每码一次、总次数上限、停用与过期；后台生成 16 位分组码，明文仅创建时返回一次。
- **开发模拟支付**：`NOMI_PAY_MOCK=1` 必须同时 `NOMI_DEV_MODE=1`（否则启动报错），`POST /api/v1/pay/mock/{orderId}` 走同一入账函数；生产严禁开启。
- **依赖**：新增 `server/requirements.txt`（`cryptography==43.0.3`、`segno==1.6.1`），`server/Dockerfile` 构建时安装并准备 `/secrets`；`server/docker-compose.yml` 增加微信支付证书只读挂载示例；`.env.example` 补充设备数与微信支付全部变量。

### PRO 锁定与提示弹窗（首版）
- **锁定范围**：AI 创作歌曲 / AI 哄睡音乐（`AiMusicSheet`、`AiMusicActivity` 拦截并展示锁定页）、诺眠专属 TTS 声线云深 / 景行 / 清风 / 墨言（`PlaybackSheets`）、账号云同步与 WebDAV / 自定义 HTTP 第三方云盘（`MeTab.showSync` 选择 / 保存 / 同步全拦截并保留 `SyncClient` 门控）；基础阅读、听书、基础声线、书签等保持免费。
- **文案**：`MeTab.showProLockDialog` / `showProSheet` 首版曾采用偏「卖惨」的语气，已在同日修订中统一改为温和、不施压的表述（见上方「赞助流程与社区收口修订」），明确免费功能完整可用、量力而行；提供 ¥60/年、¥6.6/月、兑换码入口，微信支付可用时跳转系统浏览器并轮询订单，未配置时自动切换个人收款码赞助流程。

### 登录、设备与用户画像
- **仅验证码登录**：客户端移除密码登录、注册密码、修改密码、忘记密码全部入口；服务端删除 `/auth/register`、`/auth/login`、`/account/password`、`/auth/password/reset`，`PURPOSES` 仅保留 `login`、`change_email`、`delete`，注销账号只需验证码。
- **设备限制**：每个账号最多同时登录 3 台设备（`NOMI_MAX_DEVICES`，0 不限）；客户端持久随机 `device_id` 并发送 `X-Device-Id / X-Device-Name / X-Device-Platform / X-Client-Version`；超限登录返回 `403 device_limit`；新增 `GET /api/v1/account/devices`、`DELETE /api/v1/account/devices`（不能移除当前设备），「账号管理 → 登录设备」可查看并移除旧设备。
- **内容偏好画像**：`GET/POST /api/v1/account/portrait`，仅允许 `genres / themes / moods / listenTimes`（最多 16 项、单项 ≤24 字）、`occupation / feedback / aiVoicePref`（≤200 字）与 `allowRecommendations / allowAnonymousAnalytics` 开关；数据存 `users.portrait_json`，只用于 AI 推荐与改进服务，不收集书籍正文、书签内容或界面素材；「账号管理 → 内容偏好」可视化编辑。

### 运营后台 `/admin`
- 全新深色玻璃风界面（概览 / 用户 / 订单 / 兑换码四标签页）：运营统计（用户、PRO 用户、已支付订单与收入、待支付、设备数、兑换码、画像人数、7 天内到期、今日额度用量等）；用户搜索与详情（PRO 状态 / 生效与到期时间 / 方案 / 来源、订单、`pro_grants` 发放记录、画像、设备、同步概况与完整 JSON）；补发 / 撤销 PRO、禁用 / 恢复、移除设备、删除用户；订单按状态与关键字检索；兑换码生成 / 停用 / 删除。

### 文档与其他
- 更新 `LegalDocs`（用户协议 / 隐私政策 / 用户说明）：NOMI PRO 付费与微信支付、不自动续费、退款原则、兑换码规则；支付与会员信息、登录设备信息、内容偏好画像的收集范围；社区发布外链元数据方案说明。
- 更新 `docs/account-sync-api.md`（全面改写为新接口契约）、`server/README.md`、`server/ADMIN_GUIDE.md`（微信支付商户配置与验证闭环）、官网介绍页 `LANDING_HTML`、`README.md`、`TRADEMARK.md`（移除收款码表述，改为官方支付渠道标识）。
- 服务端测试重写为 29 项并全部通过：`python -m unittest discover -s server/tests -v`（含微信回调验签 / 解密测试，未安装 `cryptography` 时跳过）；加入赞助核验与页面文案断言后共 32 项全部通过。
- **社区 / 个人上传**：方向为轻量外链元数据（服务器只存标题 / 简介 / 标签 / 外链，文件由用户自有云盘承载；免费服务器不适合托管 200MB 文件）；同日修订已删除客户端上传 / 发布 / 草稿审核代码与入口，云端社区 API / UI 仍未实现，后续单独迭代。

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
