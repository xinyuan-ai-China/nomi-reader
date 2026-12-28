# 内置语音自查报告（v0.5.0）

> **v0.9.0 / v0.9.1 更新说明**：本报告针对 v0.5.0 的 8 kHz `vits-icefall-zh-aishell3` 内置语音。v0.9.0 起内置模型替换为 Kokoro-82M 多语言 int8（`kokoro-int8-multi-lang-v1_0`，24 kHz，中英混读，8 个精选中文音色，编号 0–7）；v0.9.1 起进一步升级为 **Kokoro-82M-v1.1-zh int8（`kokoro-int8-multi-lang-v1_1`，24 kHz，103 个音色 / 100 个专业中文说话人，本应用精选 8 个中文音色：0 知夏、1 温言、2 书瑶、3 清歌、4 云深、5 景行、6 清风、7 墨言）**，模型资源约 185 MiB（比 v1.0 增加约 33 MB）；语速范围 **0.25×–4.00×**、音调范围 **0.30–3.00（约 3.3 个八度）**，内置语音语速走 sherpa-onnx speed，音调优先用 AudioTrack `PlaybackParams` 变调，设备不支持时回退到内置纯 Java PCM WSOLA 变调（`PcmPitchShifter`）。下文关于「174 个基础音色 / 仅中文 / 8 kHz / AISHELL-3」的描述仅代表 v0.5.0–v0.8.0 的旧模型；当前版本的行为、边界与实测记录见 `CHANGELOG.md` 的 v0.9.1 / v0.9.0 条目与 `README.md`。

> 对应需求 1：「自查一下，内置的语音能否满足基本的所有功能」。
> 方法：静态审查 `LocalTts.java`、`SystemSpeaker.java`、`TtsProviders.java`、`PlaybackService.java`（v0.5.0 语音参数路径）、`ScriptBuilder.java`（文本切分），结合 `apk/fetch-deps.sh`、`apk/build.sh` 与 v0.4.0 在 MuMu（x86_64，Android 模拟器，无系统 TTS 引擎）上的实测记录。本机无 JDK/Android SDK，报告不含新的编译/运行实测，v0.5.0 的结论以代码路径为准。

## 1. 结论先行

**可以满足「基本的所有功能」——内置离线语音（诺眠离线语音，sherpa-onnx + AISHELL-3 VITS）能够独立承担离线中文朗读主链路**：

- 安装即用、完全离线、无需系统 TTS 引擎、无需联网、无需下载；
- 中文正文通读、`扮演读书`（按说话人切换声线）、`三人解说`（三条声线）、`哄睡故事`（柔声慢读）四种模式都能驱动；
- 174 个基础音色（sid 0 ~ 173），支持语速（sherpa 原生 speed，0.5 ~ 2.0）、音高（AudioTrack `PlaybackParams.setPitch`，0.5 ~ 2.0）与音量；
- 长段落在 `ScriptBuilder.splitLong` 阶段已切成 ≤190 字的短段，不会把整章塞给 `tts.generate`；
- 数字、日期、电话等由随包的 `number.fst` / `date.fst` / `phone.fst` 与 `lexicon.txt` 处理；首次初始化约 4 ~ 5 秒、之后每段约 2 ~ 3 秒级；失败自动回退链完整。

**但它的能力边界同样明确**（下列场景建议配合系统 TTS 或用户自配的云端 TTS）：

| 边界 | 说明 |
| --- | --- |
| 语言 | **仅中文**。英文单词、生僻符号会出 `OOV`（v0.4.0 日志中出现 `OOV ·`、`OOV v`），被跳过或读不准，不会崩溃 |
| 音质 | AISHELL-3 训练语料 8 kHz，属于清晰的「电话音质」，不如系统/云端自然 |
| 情绪 | 没有真正的情绪模型；「情绪」是通过音高、语速、音量（`voiceParams` 中的 emotion 调整）模拟的 |
| 多音字 / 专名 | 依赖 `lexicon.txt` 词条与模型；未收录的专名/多音字可能读错（约 180 MB 的 `rule.far` 未打包） |
| 音高实现 | 变调由 `AudioTrack.setPlaybackParams` 完成，个别设备/输出可能拒绝（代码 `catch` 后按原音播放，不会中断，但用户无感知） |
| 首次延迟 | 首次合成需加载模型（4 ~ 5 秒），期间界面显示「正在准备」；之后常驻内存，速度正常 |
| 音色自定义 | 需要给角色手动填 sid 编号（0 ~ 173），不如云端用音色名直观 |

## 2. 能力矩阵

| 能力 | 系统 TTS | 内置离线语音 | OpenAI 兼容 | ElevenLabs | 自定义 HTTP |
| --- | --- | --- | --- | --- | --- |
| 离线可用 | ✅（取决于系统引擎） | ✅ 完全离线 | ❌ | ❌ | ❌（取决于端点） |
| 中文朗读 | ✅（需中文语音数据） | ✅ | ✅ | ✅ | ✅（取决于服务） |
| 英文 / 数字 / 日期 | ⚠️ 取决于系统引擎语言数据 | ⚠️ 中文为主，数字/日期/电话有规则；英文会 OOV | ✅ | ✅ | ✅ |
| 多角色声线 | ⚠️ 靠 pitch/rate 模拟 | ✅ 174 个 sid + pitch/rate | ✅ 音色名 | ✅ voice id | ✅ 自定义字段 |
| 音色自定义入口 | 角色面板 / 引擎设置 | 控制台「声音 → 角色声线」填 sid | 填音色名 | 填 voice id | 模板变量 |
| 语速 | ✅ `setSpeechRate` | ✅ sherpa speed（0.5–2.0） | ✅ speed 字段 | ⚠️ 取决于接口 | ✅ 模板 `{{speed}}` |
| 音高 / 语气 | ✅ `setPitch` | ⚠️ AudioTrack 变调（设备相关） | ⚠️ 主要靠选音色 | ⚠️ 靠选音色 | ✅ 模板 `{{pitch}}`/`{{emotion}}` |
| 情绪 | ⚠️ 仅 pitch/rate/volume | ⚠️ 仅 pitch/rate/volume | ⚠️ 无（由模型表现） | ⚠️ 部分模型支持 | ✅ 模板 `{{emotion}}` |
| 长文本 | ✅ | ✅（脚本先切 ≤190 字段落） | ✅（按段请求） | ✅（按段请求） | ✅ |
| 失败回退 | 系统朗读失败 → 内置语音 | 提示并允许重试 | 云端失败 → 系统 → 内置 | 同左 | 同左 |
| 需要密钥 / 联网 | 否 | 否 | 是 | 是 | 取决于端点 |

## 3. 内置语音逐项自查

### 3.1 声线与角色映射

- `LocalTts.SPEAKER_COUNT = 174`，`LocalTts.speak(text, sid, pitch, rate, volume, uttId)` 会把 sid 钳制到 `0..173`。
- `PlaybackService.parseSid(voice)`：角色或引擎的音色字段是纯数字且在 `0..173` 内则作为 sid，否则回落到 `0`。
- `扮演读书`（`MODE_ROLE`）：旁白固定 `pitch=0.96, rate=0.92`；角色取 `Characters.CharacterInfo` 的 `pitch/rate`（默认值来自 `Characters.DEFAULT_PITCH/DEFAULT_RATE`），并优先使用角色自己的 `voice`（数字 sid 或云端音色名）。
- `三人解说`（`MODE_THREE`）：讲述者（NARRATOR）`0.96 / 0.95`，观察者（ANALYST）`1.06 / 1.02`，共情者（COMPANION）`1.12 / 1.00`；云端引擎还可分别指定 `voiceAnalyst` / `voiceCompanion`。
- `哄睡故事`：统一 `pitch=0.92, rate=0.82`；通读：`0.96 / 0.92`。
- 情绪微调：angry +0.10/+0.10，sad −0.06/−0.12，warm +0.03/−0.04，whisper −0.02/−0.08 且音量 0.65，fear +0.12/+0.08，urgent +0.05/+0.12，happy +0.06/+0.04。
- v0.5.0 新增：`pitch *= Prefs.voicePitch(this)`（0.75–1.35）、`rate *= Prefs.playbackSpeed(this)`（0.5–2.0），最后统一钳位到 `0.5–2.0`。也就是说在很慢/很快或很沉/很亮的极端设置下，情绪差异会被钳位部分抵消，这是有意的安全边界。

### 3.2 语速

- 链路：控制台「声音 → 语速」→ `PlaybackService.setSpeed` → `Prefs.setPlaybackSpeed` + `applyAudioPrefs` → 若正在播放则 `startAt(segIndex)` 用新参数重读当前小段。
- 内置语音：`rate` 直接传给 `tts.generate(text, sid, rate)`（sherpa-onnx 原生语速，改变时长、基本不改变音高），这是最可靠的一路。
- 系统朗读：`SystemSpeaker.speak(text, pitch, rate, volume, id)`，对应 `TextToSpeech.setSpeechRate`。
- 云端：OpenAI 兼容 / 自定义 HTTP 走 `speed` 字段；ElevenLabs 由接口自身处理；远程 MP3 播放时 `applyRemoteSpeed` 通过 `MediaPlayer.setPlaybackParams` 调速，失败静默忽略。
- 段间停顿也会按语速缩放（`delay = max(60, delay / speed)`）。

### 3.3 音调 / 语气

- 内置语音的 `pitch` 通过 `AudioTrack.PlaybackParams.setPitch(pitch)` + `setSpeed(1.0f)` 实现（仅当与 1.0 相差 > 0.02 时设置），属于输出端变调；`catch (Throwable ignored)` 保证不支持 `PlaybackParams` 的设备仍按原音播放。
- 这是「人物语气自定义化」在无情绪模型下的可行路径，但要注意：变调不改变合成结果，个别机型可能不生效或带来轻微失真；如果后续要强化，可考虑把全局音调也映射到 sherpa 的音高/时长参数，或在设置里给出「本机可能不支持变调」的提示。
- 系统 TTS 用 `setPitch`，通常可用；云端则取决于服务商是否支持音调字段（自定义 HTTP 模板可用 `{{pitch}}`）。

### 3.4 文本处理与发音

- `ScriptBuilder.splitLong`：超过 170 字的段落按句末（≥70 字）、逗号（≥150 字）或 190 字硬切；配合 `OfflineTtsConfig.maxNumSentences=1`，每次 `tts.generate` 只处理一个短段，既降低首段延迟也便于高亮/跳转。
- 标点停顿由模型停顿与 `silenceScale=0.2f` 决定；`noiseScale=0.667f`、`noiseScaleW=0.8f`、`lengthScale=1.0f`。
- `lexicon.txt` 提供词组读音（多音字、专名）；`phone.fst` / `date.fst` / `number.fst` 处理数字、日期、电话号码；OOV 字符会告警并跳过，不会导致整句失败。
- 已知现象：v0.4.0 实测日志只有 `OOV ·`、`OOV v` 两条 sherpa 警告，无 `NomiLocalTts` 错误。

### 3.5 性能与稳定性

- 合成在单线程 executor 上进行；引擎初始化在首次 `speak` 时完成，`numThreads = max(2, min(4, cpus))`，CPU provider；之后常驻内存。
- 每次 `speak` 都会 `gen++` 并 `stopTrack()` 取消上一段（暂停、切段、停止都不会串音）；`onDone` 在硬件播完缓冲尾部后回调（`getPlaybackHeadPosition`），保证段序不抢拍。
- 失败路径：`handleLocalFailure` 释放引擎、提示「内置离线语音暂时不可用」并允许点播放重试；云端失败会 `remoteBroken=true` 并回退到系统 → 内置；系统失败会 `systemBroken=true` 并回退到内置，且只提示一次「系统朗读未能启动，已自动改用诺眠离线语音（内置，离线可用）」。

### 3.6 潜在缺陷 / 风险（按 v0.5.0 状态）

| 风险 | 影响 | 状态 / 建议 |
| --- | --- | --- |
| 仅中文，英文/符号 OOV | 英文单词、网址、特殊符号读不出 | 已知边界；如需多语言请切系统/云端 |
| 8 kHz 电话音质 | 音色不如真人有声书 | 模型固有；可在文档与设置中提示 |
| 音高依赖 AudioTrack `PlaybackParams` | 少数设备变调无效且无提示 | v0.5.0 保留静默降级；后续可在设置页加自检提示 |
| 音色 sid 需手填 | 普通用户不知道哪个编号好听 | 「声音」弹层已显示音色、音高、语速；后续可加音色试听列表 |
| 首次合成 4 ~ 5 秒 | 第一次点播放会等待 | v0.5.0 控制台在准备阶段显示「… 正在准备内容」，并避免重复点击 |
| 空闲时不释放引擎 | 占用内存换取下次秒开 | 设计权衡；服务销毁时 `LocalTts.release()` 释放 |
| 云端与内置 `voice` 字段语义不同 | 切引擎后数字串在云端可能无效 | 控制台角色编辑弹层已写明「内置填 0–173 编号，云端填音色名」 |
| 角色提取面板随纯阅读重写移除 | 新用户没有便捷入口重新提取/查看角色 | 控制台「声音 → 角色声线」可编辑已有角色；后续可在设置里加「重新识别角色」入口 |

## 4. 给用户的直白总结

1. **内置语音能撑起基本所有功能**：只要书是中文，不联网、没有系统 TTS 也能听完整本书，角色、三人解说、哄睡、变速、变调、定时、后台播放全部可用。
2. **什么时候需要外援**：书里英文/外文较多、对音质与情绪要求较高，或想用更自然的真人感音色 → 在「设置 → 朗读引擎」切到系统 TTS，或由你自行配置云端 TTS（需要自备 API Key）。
3. **v0.5.0 为语音体验做的增强**：
   - 播放器控制台可直接拖 **语速** 与 **音调/语气**，并提供快捷档位；
   - 「声音」弹层可逐个编辑角色的 **音色 / 音高 / 语速**，保存后立即生效；
   - 语速与音调对所有模式统一生效，且叠加在角色/情绪参数之上再安全钳位。
4. 本次审计**未改动** `LocalTts.java`、`SystemSpeaker.java`、`TtsProviders.java` 的朗读核心逻辑；只在 `PlaybackService.voiceParams` 增加了全局语速/音调乘数，并在控制台提供调节入口。
