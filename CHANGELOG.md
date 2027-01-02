# 更新日志

## v2.0.1（2027-01-01，versionCode 20001 · 本地整改包）

> 版本号 **2.0.1 / versionCode 20001**（`AndroidManifest.xml`、`BuildInfo.java` 同步）。本地包 `apk/nomi-2.0.1.apk`（169,009,334 字节，SHA-256 `1607A268C7A32B87A61C2E85A4CA34A41E3D2E719D78858429133BF085FE94BF`，`apk/debug.keystore` 签名，可直接覆盖升级）；`apk/nomi-2.0.0.apk` 与 `apk/nomi-2.0.0-activity.apk` 保留不动。本版本 App 源码与 APK 仅本地构建，不提交仓库；官网与 GitHub Releases 展示版本仍为 v2.0.0。

### 服务端与后台
- **兑换码不可设置永久**：`POST /api/v1/admin/redeem-codes` 必须携带晚于当前时间的毫秒时间戳 `expiresAt`，缺失 / `0` / 过去时间 / 布尔值 / 非整数统一返回 `400 invalid_expires`（「必须设置兑换码有效期（毫秒时间戳），不支持永久有效」）。
- **历史永久码自动失效**：`expires_at <= 0` 的兑换码一律按已过期处理（列表派生状态为 `expired`，兑换返回 `400 redeem_expired`）；服务启动自检与后台「校验并修复兑换记录」会将其置为当前时间失效，并在结果中返回 `expiredPermanentCodes`。
- **后台表单**：有效天数改为必填（1–3650 天，默认 30），移除「0 = 永久」「永久有效」选项与话术，生成时始终发送 `expiresAt`；最近生成批次与列表展示有效至时间。
- **云同步服务端强制校验 PRO**：新增 `_pro_required()`，`GET /api/v1/sync` 与 `PUT /api/v1/sync` 每次请求都按服务器当前时间校验 `users.pro_until > now`；未登录返回 `401 unauthorized`，已登录但当前不是 PRO 返回 `403 pro_required`（「该功能为 NOMI PRO 权益，请先开通或兑换会员」），读写均拒绝且不改动云端数据；到期边界 `pro_until == now` 视为过期。兑换码、微信支付、个人收款码赞助、后台补发 / 撤销与到期均在下一次请求即时生效。
- **验证码发件人显示为官方名称**：验证码邮件 `From` 头改为 `NOMI（诺眠）官方 <发件邮箱>`（RFC 2047 编码），避免收件箱直接显示邮箱用户名；新增 `NOMI_SMTP_FROM_NAME` 可自定义显示名，`NOMI_SMTP_FROM` 支持 `显示名 <邮箱>` 写法。要隐藏邮箱地址本身并去掉部分邮箱的「代发」标记，仍需在 Brevo 验证自有域名并改用该域名发件地址。
- **测试与文档**：`server/tests/test_nomi_server.py` 45 项测试全部通过（新增 `SyncProTests.test_sync_requires_pro_confirmed_by_server`，覆盖未登录、非 PRO 读写拒绝、兑换后放行、到期边界、后台补发恢复与撤销后立即拒绝；新增 `MailerHeaderTests` 校验发件人显示名与地址；另含有限有效期、历史永久码失效与 `/auth/me` 实时 PRO 状态用例）；同步更新 `server/ADMIN_GUIDE.md`、`server/.env.example`、`server/README.md`、`docs/account-sync-api.md`。

### App 会员体验（仅已充值 / PRO 生效中用户可见差异）
- **会员状态实时以服务端为准**：点开黑金会员卡 / 会员页（含关于页会员入口）时，已登录账号先请求 `GET /api/v1/auth/me`，由服务端按当前时间实时计算并返回 `proActive` / `proUntil`；拿到结果后更新本地缓存再渲染页面，因此后台补发、撤销、到期或其它设备开通都会立即反映。仅在网络异常时才回退显示本机缓存并提示。服务端接口测试新增 `test_auth_me_reads_current_pro_status`，验证同一有效会话在 PRO 到期后立即读取为 `proActive: false`。
- **会员页对已开通用户**：进入「我的」或关于页会员入口后，黑金卡与会员弹层标题显示「感谢支持 · NOMI PRO 生效中」，先感谢支持并展示有效期、剩余天数与来源；随后展示「会员使用说明」5 条（账号云同步与备份、云盘 · NAS 导入、专属 TTS 声线、AI 音乐、续费与到期），隐藏原 2×2 权益营销卡。
- **续费口径**：已开通用户的按钮与提示改为「续费 ¥60 / 年」「续费 ¥6.6 / 月」「我有会员兑换码（续费顺延）」「兑换并续费」，说明续费天数从当前到期时间起顺延、不自动续费 / 扣款、到期自动回到免费版；未开通用户页面与文案保持原样。
- **整卡可点**：我的页黑金会员卡整卡可点开会员弹层；关于页会员入口对已开通用户显示「会员与续费」。

### App 服务端权威 PRO 校验
- **只认服务端 `proActive`**：`MeTab.isProActive` 及会员相关判断不再用设备本地时钟比较 `p.proUntil`，只读服务端 `/auth/me` 按当前时间计算的 `proActive`；服务端仍生效但本机时钟超前时，剩余天数至少显示 1 天。
- **实时确认入口**：新增 `MeTab.requireServerPro`，先显示「正在向服务器确认会员状态…」并请求 `GET /auth/me`，仅当服务端返回 `proActive=true` 才放行；网络异常拒绝进入并提示「无法向服务器确认会员状态，请检查网络后重试」。已接入云盘 / NAS 导入、AI 音乐入口与打开、AI 哄睡多组对话、专属声线试听 / 选择、同步类型选择 / 保存、多模型槽位与 nomi_tts 选择 / 编辑等入口。
- **`SyncClient` 行为**：账号云同步不再用本地缓存预拦截，直接请求 `/api/v1/sync` 由服务端裁决；收到 `403 pro_required` 时展示服务端提示并刷新 `GET /auth/me` 更新缓存。WebDAV / 自定义 HTTP 上传 / 拉取前先调用 `GET /auth/me` 由服务端确认 PRO。

### 本地验证
- 签名校验：`apksigner verify -v --print-certs` 通过（v2 / v3 签名，证书 `CN=Zhenshu Debug, O=Zhenshu, C=CN`，SHA-256 `8cce36bf80494cae7bb30878f40d54d90bc00704cce10c3280e2d8dcdab822fa`）；`zipalign -c 4` 通过；`aapt2 dump badging` 确认 `versionCode=20001`、`versionName=2.0.1`。
- 新文案已核验写入安装包 dex（感谢支持 / 会员使用说明 / 续费金额与续费提示等），并确认包含 `requireServerPro`、`pro_required`、「正在向服务器确认会员状态」「无法向服务器确认会员状态」等新标识与文案。

## v2.0.0（2026-12-30，versionCode 20000 · 重大版本）

> 版本号 **2.0.0 / versionCode 20000**（`AndroidManifest.xml`、`BuildInfo.java` 同步），本地正式包 `apk/nomi-2.0.0.apk`（`apk/debug.keystore` 签名，可覆盖升级）；旧 `apk/nomi-1.2.0.apk`、`apk/nomi-1.9.9.apk` 等历史包保留不动。

### 门禁与安全
- **严格 AI API Key 门禁**：扮演读书 / 说书 / 哄睡故事 / 翻译听在未配置 API Key 时统一弹窗拦截，并提供一键「前往配置 AI API Key」；非会员 AI 模型槽位限制为 1 个（`AdvancedDeveloperActivity`）。
- **导入校验**：书籍 / 音乐导入同时校验 MIME 类型与扩展名白名单，拒绝伪装文件。
- **封面代理防 SSRF**：`server/nomi_server.py` 新增 `GET /api/cover?url=...` 封面转发缓存接口，仅允许 HTTPS + 来源域名白名单、拒绝内网/回环/保留 IP、逐跳校验 3xx 重定向、限制 4 MB；`RemoteCover` 直连源站失败时经该接口兜底拉取。

### 底层算法
- **LocalTts**：新增首尾死静音修剪 + 6ms 半余弦淡入淡出包络，消除分段过渡卡顿与爆音。
- **MusicAi**：升级 5 帧中值滤波、八度跳变抑制、调内音阶吸附，并结合 `LlmClient.chatAuto` 联合乐理和弦校正。

### 主题与交互细节
- **节日主题**：新增「中国新年 · 岁朝朱金」与「圣诞冬夜 · 松杉壁炉」两套护眼暗调主题（`Ui` / `SettingsActivity`）。
- **Ui.Segmented**：根治切回第 0 项失灵的 Bug。
- **全站圆形图标**（含 `circleCtl`）精确居中；睡眠定时新增月相渐变圆环、按钮实时联动与可手打输入自定义分钟数；三路混音补回「平衡音量」开关。
- **布局修复**：资产页「继续聆听」卡片高度/比例修正；发现页筛选胶囊改两列换行不截断，底部永久固定「AI 哄睡对话」且不遮挡列表；设置/集锦/迷你条残余字符 glyph 统一替换为 `ic_nomi_*` 双色图标。

### 播放器与发现页
- **统一控制舱**：朗读 / 音乐共用 44dp 顶栏、220×220dp 圆角 24dp 封面光晕、液态玻璃控制舱与主控三键；工具行对称收束为 4 项（朗读去 AI 音乐；音乐去歌词并改为「歌单」直达歌单选择页）。
- **歌词视窗**：播放页中间文字改为舒朗 3 行渐隐视窗；点击音乐中间歌词打开真全屏沉浸式歌词页。
- **AI 音乐**：面板升级为 v5 极光头卡；`PlaybackConsole` / `AdvancedDeveloperActivity` 四模块分段 Tab、NOMI PRO 黑金琥珀弹层等保持。
- **声线面板**：`PlaybackSheets.showVoiceSpeed` 提供「全部 / 中文女声 / 中文男声 / 外文声线」四枚分组胶囊；系统 TTS 下仍彻底隐藏声线分组、内置列表与 PRO 自定义，仅保留语速/音高。
- **音乐页切页**：顶部「信息 / 歌词·曲库」、歌词区「歌曲信息」、播放页「⋯ / 歌词 / 曲库」均经 `requestTab()` / `EXTRA_TAB` 100% 切换；空曲库时信息页展示优雅空态与「去本地曲库」按钮。

### 文档与站点
- 官网 v5 首页与独立三栏帮助文档（`/docs.html`）版本标识升级为 v2.0.0；官网仅在导航/页脚保留「帮助文档」入口。
- `README.md` / `CHANGELOG.md` 同步至 v2.0.0；`docs/NOMI-v5-P5-Regression-DoD.md` 与 `P6-Architecture.md` 保留。

---

## v1.9.9（2026-12-30，versionCode 19900 · 本地测试包 · UI 全面美化）

> 本地测试版本，版本号 **1.9.9 / versionCode 19900**（`AndroidManifest.xml`、`BuildInfo.java` 同步）；旧的 `apk/nomi-1.2.0.apk` 保留不动，新包为 `apk/nomi-1.9.9.apk`（仍由 `apk/debug.keystore` 签名，可直接覆盖升级）。

### 参考 `UI指导/NOMI-UI-Mockups-v5-redesign.html` 的 UI 全面美化
- **v5 双主题设计 token（`Ui.applyTokens`）**：
  - 日间「暖宣纸」：`BG #F7F4EC / BG2 #EFEAE0 / CARD #FFFDF9 / CARD2 #F4EFE4 / FILL #EAE4D8 / TEXT #181924 / BRAND #4E52E6 / BRAND2 #7666F2 / GOLD #BC8534 / OK #1D9668 / WARN #D67630`；
  - 夜间「深夜天鹅绒」：`BG #0B0D16 / BG2 #101321 / CARD #141726 / CARD2 #1A1E31 / FILL #20253B / TEXT #F5F1E8 / BRAND #8A8EFF / BRAND2 #AA96FF / GOLD #E6B86E / OK #43CA93 / WARN #F2A45A`；
  - 页面底色改为 `BG → BG2` 柔和纵向过渡，玻璃层、卡片阴影、描边、阅读高亮、Scrim 全部切换到 v5 token。
- **组件重绘（`Ui` / `UiKit`）**：主按钮 / 主控播放键改为品牌靛蓝 → 紫罗兰渐变 + 白色文字；次按钮改为 card 底 + 细描边；内容卡片默认圆角 16 / 列表分组圆角 15；底部弹层顶部圆角 26 与 grabber 38；开关、进度条、头像渐变、VIP 黑金卡片、金按钮全部对齐 v5；新增 `Ui.cap`（宽字距眉题）与 `Ui.titleStack`（眉题 + 28sp 大标题）。
- **首页与导航（`MainActivity`）**：底部玻璃胶囊 Tab 调整为高 56 / 圆角 28 / 选中项 `brand-soft` 药丸；迷你播放器圆角 17 / 高约 51、播放键品牌渐变；资产页头部增加「MY SANCTUARY」眉题，并新增 v5「继续聆听」主卡（封面 52×68 + 眉题/模式 + 书名 + 章节/段/声线/百分比 + 品牌渐变进度条 + 渐变播放圆钮，点击继续播放或进入聆听页）。
- **发现页**：头部增加「DISCOVER · MOONLIT LIBRARY」眉题，与 v5 卡片/胶囊/按钮样式统一（在线曲库、加载更多四态、固定底部 AI 哄睡对话、高级搜索等既有功能与接口保持不变）。
- **播放页 / AI 音乐 / 关于页**：主控播放按钮白色文字 + 渐变圆钮；AI 音乐头卡改用 v5 靛蓝 → 深紫 → 琥珀渐变；关于页月亮徽章与启动页背景改用 v5 深夜天鹅绒色系。
- **v5 严格对齐增强（第二轮）**：
  - **默认主题改为深夜天鹅绒深色**（与 v5 mockup 默认一致；未设置过外观的用户首次打开即为深色，可在 设置 → 外观 切回日间 / 夜间 / 跟随系统）；
  - **自绘线性矢量图标 `NomiIcon`**：24×24 光学网格、1.7dp 圆头笔触，替换底部 4 个 Tab（书本 / 罗盘 / 声波 / 人像）、资产页金刚区 4 项（导入书籍 / 导入音频 / 白噪声 / 记忆书签）与搜索按钮；白噪声使用琥珀金强调色；
  - **编辑部风格封面**：封面渐变切换为 v5 六套靛蓝 / 玫紫 / 青绿 / 暖橙 / 紫 / 雾蓝深色渐变 + 细白内描边 + 阴影 + 衬线书名；
  - **继续聆听主卡**：使用 v5 `tintCard`（品牌 13% → 琥珀 9% → card 渐变 tint）与品牌→琥珀进度条；播放圆钮 36dp；进度条统一为品牌→琥珀渐变；
  - **播放页 / 发现页**：播放页背景改为顶部品牌柔光渐变 `heroBg`；发现结果卡片圆角 15 / 更紧凑内边距 / 细描边；「加入资产」按钮改为品牌渐变胶囊（深色主题深墨字，浅色主题白字）；主按钮 / 主控播放键在深色主题使用 v5 深墨字 `#090B14`、浅色主题白字；
  - **AI 音乐 / 关于页 / 启动页**：AI 头卡三色靛蓝→深紫→琥珀渐变；关于页月亮徽章 / 启动页深色渐变对齐 v5。
- **功能对齐说明**：完整保留 v1.2.0 以来全部功能与接口（翻译听为「原文 AI 朗读时的小开关」而非独立模式卡；四种朗读模式、11 条离线声线与 PRO 自定义、动态平衡音量 / ducking、实时 AI 小块与缓存、隐私单句、精准高亮、歌词手动编辑与合规说明、最多 3 个 AI 模型 3 合 1 配置、Jamendo 官方 API + 内置 CC0 精选 + Internet Archive 古典公版、发现页分页与返回定位、AI 哄睡对话资产与模式锁定、缓存管理、每日自动更新检测、登录精简分流 / IP 直连 / 稳定设备 ID 与自动释放最早旧设备），未改动接口协议与线上服务配置。
- **P2–P4 全量 v5 落地（最终本地包）**：
  - **69 枚双色矢量图标**：由 v5 HTML `#ni-*` 自动提取为 `apk/res/drawable/ic_nomi_*.xml`（保留 `fillAlpha` 内填层）与 `NomiRes` 索引，删除手绘 `NomiIcon`；`Ui.iconKeyFor` 将历史字符 glyph 统一映射为双色图标，旧界面不再直接绘制符号字符。
  - **公共组件（P3）**：新增 `GlassDrawable`（API≥31 半透明液态玻璃 + 1dp 高光 + 发丝边；API<31 降级为 94% 不透明 card 底，仅用于底栏 Tab / 迷你播放条 / 播放控制舱 / 详情评论栏 / 阅读悬浮条 / AI 输入条）、`BookCoverDrawable`（b1–b6 三段渐变 + 左侧书脊折痕 + 右上暖月光斑 + 衬线书名）、`Ui.seek` 白球滑块；发现页分页改为 36dp 极简四态（加载更多 / 加载中… / — 没有更多了 — / 加载失败，点击重试）。
  - **七大模块逐屏（P4）**：01 启动页（真实 PNG + 月晕 + 三轨字体 + 徽章，仍无按钮）；02/03 极简邮箱登录与「给自己取个名字吧」昵称页（warn-soft 错误条 + `AuthUi.friendlyShort` 精简提示，零开发文案）；04/05 资产页（头像、继续聆听 eq 卡、金刚区 `audio-in`/`whitenoise`、云盘卡 v5 化、AI 对话资产「哄睡专享」标识、双色弯月书卷空态插画）；35 云盘 NAS 整页 v5 重写；06–10 发现/详情/高级搜索图标与文案精简、AI 哄睡对话全屏页面视觉（金色状态条、额度胶囊、派生气泡、放入枕边朗读、玻璃输入条）；13–28 播放控制舱 6 项工具行、播放设置严格 3 组、模式/声线/混音/定时面板图标化；22–31 音乐信息/歌词/歌单排序/AI 音乐图标化；16/29–30 阅读器五枚实体色块圆环与冗余入口清理；32–41 我的/设置/高级开发者/更新弹层（设置页严格 3 组，缓存副标含译文缓存大小；AI 模型槽位绿/金/灰状态圆点与引擎单选圆环）。
  - **差异记录**：屏 11/12 按合规条款已移除并跳过，未加假入口；翻译听保持「4 模式 + 琥珀金小开关」；详见 `docs/NOMI-v5-P5-Regression-DoD.md` 与 `docs/NOMI-v5-P6-Architecture.md`。
  - **收尾补齐**：屏 20 新增 `EnvelopeView` 实时声色包络曲线（音高 / 语速 / 温暖度滑块拖动即形变）；屏 19 系统 TTS 下彻底隐藏内置声线列表与 PRO 自定义入口、仅保留语速与音高，并将「扮演读书」置灰锁定（UI + `switchMode` 双重拦截）。
  - **官网与帮助文档**：`server/nomi_server.py` 的 `LANDING_HTML` 替换为 `UI指导/NOMI-Official-Website-v5.html`（保留 `#scenes` / `#faq` 锚点，PRO 区补赞助暂停说明），新增 `DOCS_HTML` 与 `/docs`、`/docs/`、`/docs.html`、`/docs/index.html` 路由承载 `UI指导/NOMI-Docs-v5.html` 三栏帮助文档；首页「查看帮助文档 / FAQ」→ `docs.html`，文档页「返回官网」→ `index.html`；同步导出 `server/static/index.html`、`server/static/docs.html`；CSP 对两页内联脚本分别做 sha256 哈希放行，`test_sponsor_copy_and_pages` 适配 v5 文案与互链，服务端 34 项测试全部通过。

---

## v1.2.0（2026-12-30，versionCode 12000 · 本地测试包）

> 版本号 **1.2.0 / versionCode 12000**（`AndroidManifest.xml`、`BuildInfo.java` 同步）；本地测试包 `apk/nomi-1.2.0.apk` 由 `apk/debug.keystore` 签名，可直接覆盖升级。本次未提交、未推送、未打 tag / Release。

### 布局对正修复
- **资产页云盘卡片间距**：新增 `MainActivity.addCloudDriveCard(content)` 统一设置 `topMargin=18dp / bottomMargin=2dp`（正常态与空态共用），移除 `cloudDriveCard()` 内部自带 `LayoutParams`，避免被 `addView(..., Ui.lpMatchWrap())` 覆盖后又紧贴上方金刚区；卡片内边距调整为 `14,12,12,12`。
- **修复 `setLayoutParams` 被后续 `addView(..., newLP)` 覆盖导致外边距丢失** 的 7 处：`AdvancedDeveloperActivity.usageBox`（topMargin 10）、`DiscoverTab.toggleRow`（topMargin 8）与 `advBtns`（topMargin 10）、`MusicActivity` 本地曲库标题 `head`（topMargin 16）与曲库行 `row`（bottomMargin 8）、`DiscoverTab` 资源卡底部评分/动作行 `bot`（topMargin 9）、`CloudDriveActivity` 表单卡 `card`（topMargin 12 / bottomMargin 10）。资源卡、曲库列表与云盘表单的顶部/底部留白与页面其他分组对齐。

### 功能与合规
- **离线 TTS 多声线与 Pro 自定义**：内置 11 条离线声线（8 中文 + 3 英文，中英混读），选择声线面板按实际声线展示；PRO 声线自定义支持人设音高 / 语速 / 温暖度并即时重读当前段。
- **动态平衡音量**：新增朗读 ducking（音乐在朗读时自动降至 0.42 系数），与系统音量检测联动；可在设置与播放设置中开关。
- **四种朗读模式**：统一为「通读 / 扮演读书 / 说书 / 哄睡故事」，相关文案与注释同步更新（原「三人解说」更名「说书」）。
- **实时 AI 与隐私单句**：按约 420 字小块实时改编并写入磁盘缓存；非「通读」模式默认仅展示正在朗读的这一句，不暴露前后文，需在播放设置关闭「朗读时显示原文」后才可进入阅读器。
- **精准高亮与阅读器**：阅读器跟随朗读高亮当前句，支持字号 / 行距 / 页边距 / 字体 / 五套阅读主题。
- **歌词功能与版权合规**：音乐页合并为「信息 / 歌词·曲库」，支持手动编辑歌词、导入 / 更换本机 LRC、手动联网匹配（优先 LRCLIB）；第三方兜底歌词来源（网易云音乐等）默认关闭，开启后仅作技术转接、不缓存 / 不托管 / 不上传；新增《歌词匹配与第三方来源说明》，`LegalDocs` 与官网文案同步补充权利人通知渠道（xqinquan@126.com / GitHub Issues）。
- **AI 多模型**：最多保存 3 个模型位（主模型 + 2 个备用），补充用量与预估花销本机统计、单模型连通性测试、调用前自检与故障自动切换；各入口（实时改编 / 角色识别 / 高级与开发者测试）统一调用 `LlmClient.bind(c)`。
- **全书整理前模式声明**：高级与开发者「书稿整理与人物识别」在整理全书前先弹出「全书整理 · 选择朗读模式」确认，明确全书整理范围并估算字数与费用，四种模式整理规则与播放时实时改编一致；可清除整理稿恢复原文。
- **缓存管理**：设置新增缓存管理面板 —— 缓存总览、定期清理（关闭 / 3 / 7 / 14 / 30 天）、单书 AI 缓存上限、立即清理过期缓存、清空全部缓存与云端朗读语音缓存单独清理。

### 设计交付
- **完整页面 Mockup v3**：`UI指导/NOMI-UI-Mockups-v3-full.html` 基于 `NOMI-UI-Mockups-v2.html` 样式体系，补全至 **35 屏**，覆盖当前 1.2.0 安装包的全部页面与弹层（含登录、资产空态、高级搜索、隐私单句、模式门禁、11 条声线 / 声线自定义、音乐信息 / 歌词·曲库 / 编辑歌词 / 歌词来源说明、歌单与排序、阅读器 / 阅读排版、缓存管理、云盘 · NAS、高级 · 朗读引擎 / AI 模型与用量 / 书稿整理），支持日 / 夜主题与点击放大，供设计继续优化。

### 第二轮增量（2026-12-30 晚，仍为 1.2.0 / versionCode 12000 测试包）
- **翻译听（原文 AI 朗读时的小开关）**：朗读模式保持四种（通读 / 扮演读书 / 说书 / 哄睡故事），「翻译听」不再占独立模式卡；`Prefs.translateListen` 开关位于「朗读模式与角色」面板 4 张模式卡下方及「播放设置 → 朗读」，未配置 AI 时开启会提示先配置模型。`NarrationGenerator.Stream` 在 `translate` 开关开启且 AI 可用时，按约 420 字预读窗口先调用 `LlmClient.translateChunk` 翻译为中文，再按当前模式处理（通读按句切分，扮演 / 说书 / 哄睡基于译文分轨或改编），缓存签名含 `tl=1` 与未开启翻译的缓存隔离；`PlaybackService` 对内置离线英文声线（8/9/10）自动回退中文声线；旧 `translate` 模式值迁移回通读。
- **AI 模型 3 合 1 配置**：`AdvancedDeveloperActivity.buildLlmSection` 改为顶部 `模型 1 / 2 / 3` 分段标签 + 单表单 + 槽位配置 / 自检 / 当前使用状态；下方集中放「调用前自检」「API 故障自动切换」与「Token 消耗与预估花销合计」；新增 `refreshLlmUi` / `fieldsOf` / `loadModelToForm`。
- **发现页分页与返回定位**：`DiscoverTab` 新增 `PAGE_SIZE=8`、`loadedCount`、`loadState`（加载更多 / 加载中... / 已加载全部 / 加载失败，点击重试）与底部按钮；静态保留列表、页码与 `cachedScrollY`，由详情返回时复用缓存并恢复滚动位置，不重新请求、不跳顶。
- **在线曲库合规重构**：删除 `Community.searchItunes` 与全部 iTunes 试听来源；新增 `OnlineMusic`（内置 CC0 / 公版精选助眠歌单、Jamendo 官方 API v3、Internet Archive 古典公版专题 ≥ 90 秒 MP3 过滤）；`Prefs.jamendoClientId` 与「高级与开发者 → 在线曲库」配置；CC BY-NC 代码层过滤；`Community.recordTrackSource/trackSourceLine` 与音乐信息页「来源 / 许可」行。
- **朗读选项页精简**：`PlaybackSettingsActivity` 移除「AI 改写本段」「AI 哄睡文稿」入口。
- **AI 哄睡对话**：新增 `SleepChat` 与发现页底部**固定悬浮**入口条（FrameLayout 固定在底部导航上方 14dp、左右 20dp，不随列表滚动，列表底部预留 96dp 滚动空间）；`Library.importChat/isChatBook/chatBooks`；1 个对话 = 1 个独立资产；非会员最多 1 个（超出引导开通 PRO）；对话资产在 `PlaybackService`、`PlaybackSheets` 多处强制锁定「哄睡故事」模式。
- **关于页合并入口**：`MeTab.showAbout` 新增「前往官网 / 帮助文档」→ `https://nomi-reader.duckdns.org/#faq`；`SettingsActivity` 关于项副标题同步。
- **登录与网络修复**：`AuthUi` 初始仅邮箱 + 验证码，验证通过后按 `Profile.created` 分流，新邮箱再弹「设置昵称」；`AccountStore.apiRequest` 增加 `Connection: close`、3 次自动重试与 `transportError` 可定位错误（DNS / 超时 / TLS / 拒绝连接 / 连接重置）。
- **官网文案与测试**：`server/nomi_server.py` 落地页更新至 v1.2.0 并补翻译听 / AI 哄睡对话 / 在线曲库 / 分页 / 登录分流文案；`test_sponsor_copy_and_pages` 同步断言并移除 iTunes 试听文案。
- **UI 指导 v3**：`UI指导/NOMI-UI-Mockups-v3-full.html` 更新至 **41 屏**，新增/更新：发现页（场景标签 + 推荐歌单 + 加载更多 + AI 哄睡对话长条）、发现页 · 加载更多四态、AI 哄睡对话弹层、登录页（精简）+ 设置昵称步骤、高级 · AI 模型 3 合 1、高级 · 在线曲库（Jamendo）、关于诺眠（官网 / 帮助文档）、朗读模式与角色 / 全书整理门禁新增「翻译听」、软件更新弹窗（每日自动检测 + 主要更新内容），并同步规格表与页头说明。
- **修复登录验证码「??????nomi-reader.duckdns.org…」乱码与发不出邮件**：`AccountStore.transportError` 的中文提示此前在补丁中被误写成 `?`，已全部恢复为可读中文；同时为官方账号服务增加 **IP 直连兜底** —— 域名请求失败（DNS 解析失败 / TLS 握手被重置 / 连接中断）后，自动改用最近已知官方 IP（`FALLBACK_HOST_IPS = 34.55.249.222`，DoH 可刷新）连接，携带 `Host: nomi-reader.duckdns.org` 并仍按域名校验证书；`AuthUi` 发送失败新增明确弹窗「验证码发送失败」，发送成功继续弹「验证码已发送」提醒。
- **修复同一台手机重复登录占满 3 台设备名额 / 登不上**：`AccountStore.deviceId` 改为优先由 `ANDROID_ID + 包名` MD5 稳定派生（同一手机重新登录、覆盖安装或卸载重装保持同一设备 ID；已有安装沿用已存 ID）；登录请求同时在 `X-Device-Id` / `X-Nomi-Device-Id` 头与请求体 `deviceId/deviceName/platform/deviceModel` 上报，避免网关过滤自定义头；请求体 `replaceOldest=true`，参考服务端 `create_session` 在 3 台设备额度已满时自动下线最早活跃的旧设备并放行本次登录（不带该字段的旧请求仍返回 `403 device_limit`，保持兼容）；「我的 → 登录设备」展示设备 ID 短码，说明同一设备不会被重复计数。
- **每日自动更新检测**：`UpdateUi.autoCheck` 节流改为 24 小时（启动 / 回到前台触发，网络失败 30 分钟后可重试且不占用当天额度）；更新弹窗新增「主要更新内容」小节（解析 Release 正文为最多 6 条要点，兜底路线给出通用要点）；「稍后」不再写入 `updateSkipVersion` 永久跳过，次日仍会提示；`MainActivity` 将自动检测从 `onCreate` 移至 `onResume` 以覆盖长时间后台后的重新进入。

---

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
