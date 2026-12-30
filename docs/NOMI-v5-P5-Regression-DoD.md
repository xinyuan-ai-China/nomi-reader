# 诺眠 v1.9.9 · v5 UI 重铸 P5 功能回归与 DoD 报告

> 对照 `UI指导/NOMI-UI-Redesign-Guide-v5.md` §6 / §9 / 附录 A 与 `UI指导/NOMI-UI-Mockups-v5-redesign.html`，基于源码静态审查与 `javac` 编译校验。版本 `1.9.9 / versionCode 19900`，仅本地构建，未提交、未推送、未打 tag。

## 一、功能遗失 / 异常清单（对照 v1.2.0 基线逐项核查）

| 项 | 结论 | 说明 |
|---|---|---|
| 账号系统（邮箱验证码、新用户昵称分流、IP 直连兜底、稳定设备 ID、replaceOldest） | 未遗失 | `AccountStore` 未改协议与重试逻辑；UI 层只用 `AuthUi.friendlyShort` 展示精简错误 |
| 11 条内置离线声线 / PRO 声线自定义 / 系统 TTS | 未遗失 | 未改 `LocalTts` / `TtsProviders` / `Prefs` 数据结构 |
| 四种朗读模式（通读 / 扮演读书 / 说书 / 哄睡故事） | 未遗失 | `ScriptBuilder.MODES` 保持 4 个 |
| 翻译听（外文 → 中文） | 保留，形态与指导书 §9 不同 | 按已确认方案保留「4 模式 + 琥珀金小开关」，未恢复第 5 模式卡；`Prefs.translateListen`、`NarrationGenerator.Stream.translate` 与 `tl=1` 缓存签名未改 |
| 三路混音 / 平衡音量 / 6 条白噪 / ducking | 未遗失 | 仅对图标与文案做 v5 视觉替换，`AudioDynamics` / `Ambience` 未改 |
| 实时 AI 420 字缓存 / 隐私单句 / 精准高亮 | 未遗失 | 播放页仍按通读 / 非通读两态显示；缓存清理接口未改 |
| 歌词编辑 / LRCLIB 优先 / 第三方兜底默认关闭 / 编辑歌词本机保存 | 未遗失 | `MusicActivity` / `Prefs.thirdPartyLyricsEnabled` 逻辑未改 |
| AI 模型 3 合 1 / 自动自检 / 故障切换 / Token 遥测 | 未遗失 | `AdvancedDeveloperActivity` 只改状态圆点与图标 |
| Jamendo 官方 API + 内置 CC0 精选 + Internet Archive 古典公版 | 未遗失 | `Community` / `OnlineMusic` 检索逻辑未改；发现页仍默认展示 5 场景胶囊与 CC0 精选卡 |
| 发现页分页四态 / scrollOffset / 详情返回不跳顶 | 未遗失 | 已核验 `loadState/loadSeq/loadedCount/cachedScrollY` 逻辑保留，仅替换 UI 样式 |
| AI 哄睡对话（1 对话=1 资产、非会员 1 个、锁定哄睡故事） | 未遗失 | `SleepChat` 业务与 `Library.importChat/isChatBook`、`PlaybackService` 锁定逻辑未改；视觉重构为全屏页面，新增「放入枕边朗读」 |
| 缓存管理（AI 改编与译文缓存 + 云端语音缓存） | 未遗失 | 设置页副标新增译文缓存大小，清理逻辑仍走 `CacheManager` |
| 24 小时节流自动更新 / 镜像兜底 | 未遗失 | `UpdateUi` 只去掉文案箭头 |
| 赞助默认暂停 / 收款码不进入源码 | 未遗失 | `NOMI_SPONSOR_QR_ENABLED` 默认 `0` 未动 |
| 屏 11 发布资源 / 屏 12 我的发布 | 按确认跳过 | v1.0.0 起按合规条款已移除；未加假入口、未造假数据；发现页因此没有放置无法落地的「发布」圆钮，避免死链 |
| 屏 05 资产空态 | 已补齐 | 旧版仅一行文本卡，P4 已改为原创双色弯月书卷插画 + 衬线引导语 + 主/次按钮 |
| 屏 09 AI 哄睡对话 | 已按 v5 重构 | 由底部弹层升级为页面级全屏视觉：顶栏 + 金色状态条 + 派生气泡 + 额度胶囊 + 玻璃输入条 |

### 已知视觉 / 交互残留（不影响编译与功能）

1. 屏 17「朗读模式与角色」保持 4 模式网格 + 琥珀金「翻译听」小开关（与指导书 §6 描述的 5 模式卡片不同，属既定产品决策）。
2. 屏 08 高级搜索仍为发现页内联展开面板，未拆成独立 Activity/全屏页；来源胶囊保留古腾堡 / Jamendo / Internet Archive / CC0 之外既有的维基文库 / Openverse / 维基共享选项，未删减功能。
3. ~~屏 20 未新增动态包络曲线卡片~~ → 已补齐：新增 `EnvelopeView`（品牌紫基波 + 琥珀金暖度谐波双层柔波），三条滑块拖动过程中实时 `invalidate` 形变。
4. ~~屏 19 仅依赖既有分支~~ → 已核验并补齐：`systemTts` 判定覆盖 `type` 与 `id`；系统 TTS 下隐藏分类胶囊、11 条内置声线列表与 PRO 自定义卡，仅保留语速 / 音高；「扮演读书」卡片置灰锁定并在点击与 `switchMode` 层双重拦截。
5. 屏 28 睡眠定时沿用既有月相倒计时组件与预设/步进逻辑，仅统一图标与按钮视觉；未重新设计圆环底层绘制。
6. 内置声线（Kokoro v1.1）与 Sherpa 模型体积较大，APK 需真机冷启动验收；模板中「AI 音乐」历史行一键加入三路混音沿用 `AiMusicActivity` 既有入口。

## 二、本次补齐 / 新增清单

| 模块 | 文件 | 本次补齐 / 新增 |
|---|---|---|
| P3 公共组件 | `GlassDrawable.java` / `BookCoverDrawable.java` | 液态玻璃（API≥31 半透明 + 1dp 高光 + 发型边；API<31 94% 不透明降级）；b1–b6 精装书脊折痕 + 右上暖月光斑 + 衬线书名；`Ui.seek` 16dp 白球滑块 |
| P2 图标 | `NomiRes.java` + 69 个 `ic_nomi_*.xml` | 69 枚双色矢量图标；`Ui.icon/tintIcon`；`Ui.iconKeyFor` 统一把旧字符 glyph 映射为 `ic_nomi_*` |
| 01–03 | `SplashActivity` / `LoginActivity` / `AuthUi` | 真实 PNG + 月晕 + 三轨字体 + 徽章；极简邮箱 OTP 登录（warn-soft 错误条、无技术说明）；`friendlyShort`；新用户昵称页 0/30 计数、可跳过 |
| 04–05 / 35 | `MainActivity` / `EmptyShelfView` / `CloudDriveActivity` | 头像入口、继续聆听 Hero（eq 音柱 + play 图标）、金刚区图标修正、云盘卡 v5 化、书籍含 AI 对话资产标识；双色空态插画；云盘页整页 v5 重写（分段、连接配置卡、源条、按类型图标、导入/转阅读版胶囊） |
| 06–10 | `DiscoverTab` / `SleepChat` / `ResourceDetailActivity` | 搜索图标与联网胶囊、高级面板精简、打开即播图标、极简分页四态、AI Banner 精简；AI 哄睡对话全屏视觉；详情页渐变头卡、授权/翻译听徽章、星标/收藏/赞/回复图标、玻璃评论栏 |
| 13–15 / 17–21 / 28 | `PlaybackConsole` / `PlaybackSheets` / `PlaybackSettingsActivity` | 播放页顶栏图标、页签图标、6 项工具行（含 AI 音乐/更多）、播放控制复合图标、音乐封面占位图标；模式/混音/定时/声线面板图标；播放设置页合并为严格 3 组并去除冗余入口 |
| 22–27 / 31 | `MusicActivity` / `PlaylistActivity` / `AiMusicActivity` / `AiMusicSheet` / `MusicUi` | 音乐页标签与编辑弹层图标化、歌单与排序拖动/移除图标、AI 音乐角色与历史操作图标、AI 音乐菜单图标 |
| 16 / 29–30 | `CollectionsActivity` / `ReaderActivity` | 阅读条图标化；移除阅读器内冗余「AI 哄睡文稿」入口；排版面板改为五枚实体色块圆环 + 选中双环 |
| 32–34 / 36–41 | `MeTab` / `SettingsActivity` / `AdvancedDeveloperActivity` / `UpdateUi` | 我的页权益图标化；设置页严格三组（账户与数据四项 / 通用三项 / 关于两项），缓存副标含译文缓存大小；AI 模型槽位状态圆点（绿/金/灰）与引擎单选圆环；更新弹层文案去箭头 |
| 文档 | `README.md` / `CHANGELOG.md` / 本报告 / P6 报告 | 同步 v1.9.9 变更；保留 AGPL-3.0、品牌与本地优先声明 |

## 三、DoD §9 与附录 A 勾选

### A. 视觉质感与品牌一致性
- [x] v5 双主题 token（深夜天鹅绒为默认，暖宣纸可切换），旧色值 `#F3F4F8/#5B5BD6/#8081F0/#0B0C12/#16181F/#E7EAF1/#EDEEFC` 全工程扫描为 **0**。
- [x] 三轨字体：衬线（标题/主张/书脊书名）、无衬线（正文/按钮）、等宽（数字/英文眉题）。
- [x] 69 枚 `ic_nomi_*` 双色矢量图标已落地并索引；旧字符 glyph 统一经 `Ui.iconKeyFor` 映射后渲染，不再作为界面符号直接显示。
- [x] App Logo 在启动页（01）、登录页（02）、关于页（40）使用真实 `R.drawable.ic_launcher` PNG + 月晕容器，未重绘 Logo。
- [x] 液态玻璃仅用于底栏 Tab、迷你播放条、播放控制舱、详情评论栏、阅读悬浮条与 AI 对话输入条；普通卡片不使用。
- [x] 书脊封面 b1–b6 具备三段渐变、左侧折痕高光阴影、右上暖月光斑、衬线粗体书名。
- [x] 极简分页四态为 36dp 无描边轻胶囊 / 无框轻文字，无厚重卡片与彩色标签。

### B. 极简克制与零注释泄露
- [x] 登录页（02）正常状态干净留白，仅失败时展示 `warn-soft` 轻提示条；无昵称输入框、无登录/注册 Tab。
- [x] 昵称页（03）仅未注册新邮箱弹出，带 `0/30` 计数、主按钮「完成并进入」、文字按钮「先跳过」。
- [x] 设置页（33）严格 3 组，无 API Key / Base URL / 声线 / 混音 / 定时入口。
- [x] 播放设置（15）仅 3 组，已移除「AI 改写本段」「AI 哄睡文稿」入口。
- [x] 发现页移除 iTunes 30 秒试听；在线音乐统一为「助眠 · 轻音乐 · 古典乐库」，内置 CC0 精选打开即播。
- [x] AI 哄睡对话资产在资产页标注「哄睡专享 / 锁定哄睡」，朗读锁定「哄睡故事」。
- [x] 动态声线包络曲线卡片（屏 20，`EnvelopeView` 随音高 / 语速 / 温暖度实时形变）已补齐；系统 TTS 下已彻底隐藏内置声线分组、列表与 PRO 自定义入口，仅保留语速与音高，且「扮演读书」置灰不可选并双重拦截。

### C. 最新 41 屏功能与 7 项增量完整落地
- [x] 屏 01–10、13–41 的 v5 视觉与交互改造已落地；屏 11/12 按合规条款移除并跳过。
- [x] 翻译听仍为「4 模式 + 琥珀金小开关」，`NarrationGenerator` 预读翻译、中文声线回退与缓存签名 `tl=1` 保留。
- [x] 每日更新检测 24h 节流、镜像/浏览器兜底；分页四态与 scrollOffset 返回保持；AI 对话资产额度与锁定规则完整。
- [x] 本次未改业务接口、数据持久化 schema、服务端协议与旧参考文档。

### D. 交付物要求
- [x] `README.md` / `CHANGELOG.md` 已更新 v1.9.9；`docs/NOMI-v5-P5-Regression-DoD.md` 与 `docs/NOMI-v5-P6-Architecture.md` 已生成。
- [x] 版本 `1.9.9 / 19900`（`AndroidManifest.xml`、`BuildInfo.java`）。
- [x] 本地重打 `apk/nomi-1.9.9.apk`（`debug.keystore` 签名），旧 `apk/nomi-1.2.0.apk` 与未跟踪旧包保留不动。
- [x] 未执行 commit / push / tag / Release；`AGENTS.md`、`UI指导/`、旧 APK 未纳入版本控制。

### 附录 A 反模式红牌复核
- [x] 无单字 / 纯色块占位封面（统一 `BookCoverDrawable`）。
- [x] 无 iTunes 30 秒试听与流行歌全网搜索。
- [x] 无普通卡片玻璃化。
- [x] 无屏 11/12 假入口、假数据。
- [x] 无开发说明 / 重试策略写入手机界面（登录与设置重点复核通过）。
- [x] 无忽略隐私的同账号重复弹窗、无允许 AI 对话切换非哄睡模式。
- [x] 无第三方歌词来源默认开启、无未替换联系邮箱占位符（`LegalDocs.CONTACT_EMAIL` 沿用真实邮箱）。
- [x] 未重绘 App Logo，未改 `apk/debug.keystore`，赞助二维码保持默认暂停。
