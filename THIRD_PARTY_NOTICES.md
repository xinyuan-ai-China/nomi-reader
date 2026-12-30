# 第三方组件声明 / Third-Party Notices

诺眠 · Nomi 本身以 GNU AGPL-3.0 开源（见 [LICENSE](LICENSE)）。安装包内还包含下列第三方组件，用于提供「诺眠离线语音（内置）」离线朗读能力。它们均允许再分发，且不包含任何需要联网或按量计费的云端服务。

| 组件 | 版本 | 用途 | 许可 |
| --- | --- | --- | --- |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（`libsherpa-onnx-jni.so`、`classes.jar`） | 1.12.20 | 离线神经网络语音推理引擎与 JNI/Kotlin 接口 | Apache License 2.0 |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime)（`libonnxruntime.so`，由 sherpa-onnx 官方 AAR 打包提供） | 随 sherpa-onnx 1.12.20 | 模型推理运行时 | MIT License |
| [Kotlin Standard Library](https://github.com/JetBrains/kotlin) | 2.0.21 | `classes.jar` 运行时依赖（未修改的官方 jar） | Apache License 2.0 |
| [JetBrains Annotations](https://github.com/JetBrains/java-annotations) | 13.0 | Kotlin 标准库的注解依赖（未修改的官方 jar） | Apache License 2.0 |
| `kokoro-int8-multi-lang-v1_1` 多语言语音模型（Kokoro-82M-v1.1-zh，int8；APK 内文件：`model.onnx`（原 `model.int8.onnx`）、`voices.bin`、`tokens.txt`、`lexicon-us-en.txt`、`lexicon-zh.txt`、`phone-zh.fst`、`date-zh.fst`、`number-zh.fst`） | 取自 sherpa-onnx `tts-models` 发布页（v1.1-zh 目录；对应 [Kokoro-82M-v1.1-zh](https://huggingface.co/hexgrad/Kokoro-82M-v1.1-zh)） | 离线中文 / 英文语音合成（24 kHz，103 个音色；APK 内置 11 条声线：8 条中文 + 3 条英文，支持中英混读） | Apache License 2.0 |
| [espeak-ng](https://github.com/espeak-ng/espeak-ng) 数据（`espeak-ng-data/`，随 `kokoro-int8-multi-lang-v1_1` 模型包分发；APK 内位于 `assets/tts/espeak-ng-data/`，首次使用时复制到应用私有目录） | 随模型包（基于 espeak-ng 1.52 开发版） | Kokoro 文本前端的词典外词注音回退（音素表、词典与语调数据，约 17 MB） | GNU GPL v3（espeak-ng） |

## 说明

- `kokoro-int8-multi-lang-v1_1` 模型由 [Kokoro-82M-v1.1-zh](https://huggingface.co/hexgrad/Kokoro-82M-v1.1-zh) 经 k2-fsa 转换为 sherpa-onnx 格式并做 int8 量化；Kokoro-82M-v1.1-zh 以 **Apache License 2.0** 发布（模型卡说明其 100 个中文说话人数据由龙猫数据 LongMaoData 专业数据集无偿提供），模型卡声明其输出音频不附加版权主张。中文 / 英文文本前端使用随模型发布的 `lexicon-us-en.txt`、`lexicon-zh.txt` 与 `phone-zh.fst` / `date-zh.fst` / `number-zh.fst` 规则 FST；`voices.bin` 为官方 `Kokoro-82M-v1.1-zh/voices` 生成的音色表（共 103 个音色：55 个中文女声 `zf_*`、45 个中文男声 `zm_*`、3 个英语音色，中文 speaker id 为 3–57 与 58–102）。本应用从中选用 8 个中文音色：speaker id `3`（zf_001，知夏）、`10`（zf_008，温言）、`30`（zf_047，书瑶）、`40`（zf_073，清歌）、`58`（zm_009，云深）、`59`（zm_010，景行）、`65`（zm_016，清风）、`102`（zm_100，墨言）。模型发布页：<https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models>（`kokoro-int8-multi-lang-v1_1.tar.bz2`，SHA-256 见 `apk/fetch-deps.sh`）。
- `espeak-ng-data/` 来自 [espeak-ng](https://github.com/espeak-ng/espeak-ng)（GNU GPL v3，许可全文见 [`LICENSES/GPL-3.0.txt`](LICENSES/GPL-3.0.txt)），随模型包按原样再分发、未作修改，由 sherpa-onnx 的 JNI 库加载，对应源码可从其仓库获取。诺眠本身以 AGPL-3.0 开源；AGPL-3.0 与 GPL-3.0 兼容（AGPLv3 第 13 条允许与 GPLv3 作品组合），整包源码同样公开。
- 模型目录中的 `dict/`、`lexicon-gb-en.txt`、`README.md`、`LICENSE` 与旧版 vits 模型文件（`rule.far` 等）**没有**打包进 APK；APK 中仅包含上表列出的文件（`model.int8.onnx` 在 APK 内重命名为 `model.onnx`）。
- v0.8.0 及更早版本曾内置 `vits-icefall-zh-aishell3`（AISHELL-3 语料，Apache-2.0）；v0.9.0 起替换为 Kokoro v1.0 模型，v0.9.1 起升级为上述 Kokoro v1.1-zh 模型。
- 没有使用任何明确标注「仅限非商业用途」的语音模型（例如基于 DataBaker BZNSYP 数据集、授权为非商用的 Piper 中文模型）。Kokoro-82M-v1.1-zh 为 Apache-2.0，可用于商业与非商业用途；唯一随包的 GPL 组件为 espeak-ng 数据文件（见上表）。
- 上述 jar 与 `.so` 均为上游官方发布的未修改二进制；获取方式与 SHA-256 校验值见 [`apk/fetch-deps.sh`](apk/fetch-deps.sh)。对应源码可从各组件官网/仓库获取。
- Apache License 2.0 全文见 [`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt)；ONNX Runtime 的 MIT 许可全文见 [`LICENSES/MIT-ONNX-Runtime.txt`](LICENSES/MIT-ONNX-Runtime.txt)。

## 在线曲库与第三方内容来源（v1.2.0 增量，非随包组件）

以下服务仅在用户联网检索 / 播放 / 下载时由客户端直接访问，相关曲目与内容不随安装包分发；著作权与许可归各来源及作者所有，使用时应遵守对应许可（尤其是署名要求）。

| 来源 | 用途 | 许可 / 合规处理 |
| --- | --- | --- |
| [Jamendo](https://www.jamendo.com/) 官方 REST API v3（`https://api.jamendo.com/v3.0/`） | 在线曲库搜索扩展层：独立音乐、轻音乐与助眠 / 环境乐完整曲目（`audioformat=mp32`）；Client ID 由用户在「高级与开发者 → 在线曲库」填写并仅保存在本机 | 仅使用官方公开 API，不抓取商业音乐平台非官方接口；代码层强制展示作者署名 `artist_name` 与 CC 协议 `license_ccurl`，**自动过滤 CC BY-NC 等非商用曲目**；使用需遵守对应 CC 协议（保留署名、许可名称与来源链接） |
| [Musopen](https://musopen.org/)《The Complete Chopin Collection》（经 Internet Archive `musopen-chopin` 提供） | 内置 CC0 / 公版精选助眠歌单：肖邦夜曲、叙事曲、幻想即兴曲等完整钢琴录音 | CC0 1.0 · Public Domain（免署名、可商用）；曲目在「音乐 → 信息」展示来源、作者与许可 |
| [Freesound](https://freesound.org/) #508527「Dharamshala Rain」（作者 August Sandberg，经 Internet Archive `soundica-fs-508527-dharamshala-rain` 提供） | 内置精选歌单：自然白噪音雨声（21:17） | CC0 1.0 · Public Domain |
| [Internet Archive](https://archive.org/) 公版雨声（`AfternoonRainStorm`、`rain-sounds-for-sleep-1`）与古典公版专题（Musopen / classical 合集） | 内置精选白噪音；古典补充层搜索（仅保留 ≥ 90 秒的 MP3，过滤短音效与非音乐录音） | Public Domain Mark 1.0 / CC0 / Musopen Public Domain 等，以来源页标注为准；授权不明条目标注「授权待核实」 |
| [Openverse](https://openverse.org/)、[Wikimedia Commons](https://commons.wikimedia.org/)、古腾堡计划 / Gutendex / 维基文库 | 发现页书籍与开放授权音频检索 | 沿用原开放许可 / 公版标注；未标注开放授权的资源统一标记「授权待核实」 |

> 原 iTunes Search API 30 秒试听源已在 v1.2.0 中彻底移除；商业流行歌曲需求由「本地音频导入 + 用户手动联网匹配 `.lrc` 歌词（优先 LRCLIB，第三方兜底来源默认关闭）」承接。
