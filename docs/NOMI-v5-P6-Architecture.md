# 诺眠 v1.9.9 · P6 架构优化与回归报告

> 范围：v5 UI 重铸完成后的代码结构清理、公共组件收口与回归校验。仅基于本机静态审查与编译结果，不替代真机验收。

## 1. 架构现状（Views 单 Activity 多面板）

- 应用仍为原生 Android Views（无 Compose / 第三方 UI 依赖），`MainActivity` 承载 4 个底部 Tab（资产 / 发现 / 聆听 / 我的），各模块以 Java 代码动态构建视图：
  - `MainActivity`：资产页、底部玻璃 Tab、迷你播放条、播放页宿主；
  - `DiscoverTab`：发现页与分页状态机；
  - `MeTab`：我的、账号管理、书签/历史/收藏/关于；
  - `PlaybackConsole` + `PlaybackSheets` + `PlaybackSettingsActivity`：聆听控制台与全部播放弹层；
  - `ResourceDetailActivity` / `CloudDriveActivity` / `SleepChat` / `MusicActivity` / `PlaylistActivity` / `ReaderActivity` / `AiMusicActivity` / `SettingsActivity` / `AdvancedDeveloperActivity`：独立二级页面。
- 状态与资源目录保持原样：`Prefs`（SharedPreferences）、`Library`（书库/文件）、`Community` / `OnlineMusic`（发现与曲库）、`CacheManager`（AI 改编与译文缓存 + 云端语音缓存）、`PlaybackService`（前台播放与计时）。

## 2. 本次架构成熟化改动

| 改动 | 位置 | 收益 |
|---|---|---|
| 液态玻璃材质 Drawable 化 | `GlassDrawable.java` | 替代原先的 GradientDrawable 近似实现；API≥31 与 <31 分支收口在单一类，宿主只调用 `Ui.glass(c, radius)` |
| 精装书脊封面 Drawable 化 | `BookCoverDrawable.java` | 6 套三段渐变、书脊折痕、暖月光斑集中绘制，所有 `Ui.bookCover` 调用点零改动受益 |
| 图标资源统一索引 + 旧 glyph 兼容映射 | `NomiRes.java`、`Ui.iconKeyFor`、`Ui.iconBtn`、`Ui.listRow`、`UiKit.circle` | 69 枚 `ic_nomi_*` 单一入口；历史代码里的字符 glyph 不再直接绘制，而是映射为双色图标后渲染，降低后续新增页面的符号漂移风险 |
| 删除手绘图标类 | 删除 `NomiIcon.java` | 去除与 SVG 真值稿并行的第二套手绘路径，避免双源维护 |
| 认证错误展示与传输层解耦 | `AccountStore.transportError`（保留内部细节） + `AuthUi.friendlyShort`（UI 映射） | 网络重试与直连策略仍留在数据层，界面只消费用户可读的短句 |
| 发现页分页 / 滚动状态机保留 | `DiscoverTab` 静态缓存与 `loadState` | 详情返回不跳顶、加载更多四态与重试序列号防竞态保持稳定 |
| AI 对话资产约束集中校验 | `Library.isChatBook` + `PlaybackService` / `PlaybackSheets` | 资产页、播放页、模式面板共用同一判定，锁定「哄睡故事」不会因单页 UI 改写而失效 |
| 配色与字体单一来源 | `Ui.applyTokens` / `Ui.SERIF*` / `Ui.SANS_*` / `Ui.MONO*` | 旧色值扫描为 0；页面不再散落硬编码品牌色（黑金卡等局部装饰色除外） |
| 构建链路保持手工可复现 | `%TEMP%\opencode\nomi-build` 暂存编译 | aapt2 → javac → d8 → inject → zipalign → apksigner；源码为唯一真值，暂存目录仅用于本机构建 |

## 3. 潜在技术债与后续建议

1. **视图代码体积**：`MeTab`、`PlaybackSheets`、`PlaybackConsole`、`MainActivity` 仍为单文件大体积 Java，后续可按「页面构建器 / 状态刷新器」再拆分，但本轮为避免回归风险未做大规模移动。
2. **资源内联文案**：大量中文仍以 Java 字符串存在，后续如需多语言可逐步迁移到 `strings.xml`。
3. ~~屏 20 包络曲线~~ → 已落地 `EnvelopeView`（Canvas 双层柔波：品牌紫基波随音高/语速变化、琥珀金谐波随温暖度变化），`addCustomSlider` 通过 live 回调在拖动中实时重绘，不触碰 `Prefs` 存储结构。
4. ~~系统 TTS 隐藏内置声线列表~~ → 已修复 `showVoiceSpeed` 与 `showModes`：系统 TTS 下隐藏内置声线分组/列表/PRO 自定义卡，仅保留语速与音高；「扮演读书」置灰锁定并在 UI 与 `switchMode` 双重拦截。
5. **真机验收待办**：登录 IP 直连在故障网络下的表现、翻译听真实延迟与缓存命中、Jamendo Client ID、Internet Archive 检索质量、AI 对话 API 调用、锁屏睡眠定时精度、双主题实机截图（至少覆盖 01/02/04/06/09/13/14/17/19/21/22/28/29/32/37/40/41）。
6. **线上部署待办**：`replaceOldest` 自动下线最早旧设备需在服务端部署后生效；本机无 SSH 私钥未执行部署。

## 4. 回归与构建校验

- **资源**：69 个 `ic_nomi_*.xml` 保留双色 `fillAlpha`；旧色值扫描 0 命中。
- **编译**：75 个 Java 源文件 + `R.java`（共 76 个编译单元）经 `javac -encoding UTF-8 -source 8 -target 8` 编译通过（exit 0）。
- **打包**：使用 `apk/debug.keystore` 重打 `apk/nomi-1.9.9.apk`，保留 Sherpa 离线语音 so 与 assets；旧 `apk/nomi-1.2.0.apk` 及其他未跟踪旧包未动。
- **安全与合规**：`NOMI_SPONSOR_QR_ENABLED` 默认 `0`；真实收款码未进入源码或新 APK；`AGENTS.md`、`UI指导/` 与旧 APK 未入库；未执行 commit / push / tag / Release。
- **服务端**：`server/tests` 既有 34 项测试保持通过（本次未改服务端代码）。

## 5. 发布前清单

1. 在真机安装 `apk/nomi-1.9.9.apk`，按上表 17 个关键屏做双主题截图验收。
2. 复测登录（验证码发送、错误提示条、新邮箱昵称分流、旧设备释放）、翻译听开关、AI 哄睡对话「放入枕边朗读」。
3. 复核屏 20 声线自定义曲线与屏 19 系统 TTS 隐藏列表（见技术债 3、4）。
4. 确认真机冷启动广告 1500ms 超时、无广告时直达登录/首页且无白屏卡死。
