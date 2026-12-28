# 第三方组件声明 / Third-Party Notices

诺眠 · Nomi 本身以 GNU AGPL-3.0 开源（见 [LICENSE](LICENSE)）。安装包内还包含下列第三方组件，用于提供「诺眠离线语音（内置）」离线朗读能力。它们均允许再分发，且不包含任何需要联网或按量计费的云端服务。

| 组件 | 版本 | 用途 | 许可 |
| --- | --- | --- | --- |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（`libsherpa-onnx-jni.so`、`classes.jar`） | 1.12.20 | 离线神经网络语音推理引擎与 JNI/Kotlin 接口 | Apache License 2.0 |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime)（`libonnxruntime.so`，由 sherpa-onnx 官方 AAR 打包提供） | 随 sherpa-onnx 1.12.20 | 模型推理运行时 | MIT License |
| [Kotlin Standard Library](https://github.com/JetBrains/kotlin) | 2.0.21 | `classes.jar` 运行时依赖（未修改的官方 jar） | Apache License 2.0 |
| [JetBrains Annotations](https://github.com/JetBrains/java-annotations) | 13.0 | Kotlin 标准库的注解依赖（未修改的官方 jar） | Apache License 2.0 |
| `kokoro-int8-multi-lang-v1_1` 多语言语音模型（Kokoro-82M-v1.1-zh，int8；APK 内文件：`model.onnx`（原 `model.int8.onnx`）、`voices.bin`、`tokens.txt`、`lexicon-us-en.txt`、`lexicon-zh.txt`、`phone-zh.fst`、`date-zh.fst`、`number-zh.fst`） | 取自 sherpa-onnx `tts-models` 发布页（v1.1-zh 目录；对应 [Kokoro-82M-v1.1-zh](https://huggingface.co/hexgrad/Kokoro-82M-v1.1-zh)） | 离线中文 / 英文语音合成（24 kHz，103 个音色；APK 内置 8 个精选中文音色） | Apache License 2.0 |
| [espeak-ng](https://github.com/espeak-ng/espeak-ng) 数据（`espeak-ng-data/`，随 `kokoro-int8-multi-lang-v1_1` 模型包分发；APK 内位于 `assets/tts/espeak-ng-data/`，首次使用时复制到应用私有目录） | 随模型包（基于 espeak-ng 1.52 开发版） | Kokoro 文本前端的词典外词注音回退（音素表、词典与语调数据，约 17 MB） | GNU GPL v3（espeak-ng） |

## 说明

- `kokoro-int8-multi-lang-v1_1` 模型由 [Kokoro-82M-v1.1-zh](https://huggingface.co/hexgrad/Kokoro-82M-v1.1-zh) 经 k2-fsa 转换为 sherpa-onnx 格式并做 int8 量化；Kokoro-82M-v1.1-zh 以 **Apache License 2.0** 发布（模型卡说明其 100 个中文说话人数据由龙猫数据 LongMaoData 专业数据集无偿提供），模型卡声明其输出音频不附加版权主张。中文 / 英文文本前端使用随模型发布的 `lexicon-us-en.txt`、`lexicon-zh.txt` 与 `phone-zh.fst` / `date-zh.fst` / `number-zh.fst` 规则 FST；`voices.bin` 为官方 `Kokoro-82M-v1.1-zh/voices` 生成的音色表（共 103 个音色：55 个中文女声 `zf_*`、45 个中文男声 `zm_*`、3 个英语音色，中文 speaker id 为 3–57 与 58–102）。本应用从中选用 8 个中文音色：speaker id `3`（zf_001，知夏）、`10`（zf_008，温言）、`30`（zf_047，书瑶）、`40`（zf_073，清歌）、`58`（zm_009，云深）、`59`（zm_010，景行）、`65`（zm_016，清风）、`102`（zm_100，墨言）。模型发布页：<https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models>（`kokoro-int8-multi-lang-v1_1.tar.bz2`，SHA-256 见 `apk/fetch-deps.sh`）。
- `espeak-ng-data/` 来自 [espeak-ng](https://github.com/espeak-ng/espeak-ng)（GNU GPL v3，许可全文见 [`LICENSES/GPL-3.0.txt`](LICENSES/GPL-3.0.txt)），随模型包按原样再分发、未作修改，由 sherpa-onnx 的 JNI 库加载，对应源码可从其仓库获取。诺眠本身以 AGPL-3.0 开源；AGPL-3.0 与 GPL-3.0 兼容（AGPLv3 第 13 条允许与 GPLv3 作品组合），整包源码同样公开。
- 模型目录中的 `dict/`、`lexicon-gb-en.txt`、`README.md`、`LICENSE` 与旧版 vits 模型文件（`rule.far` 等）**没有**打包进 APK；APK 中仅包含上表列出的文件（`model.int8.onnx` 在 APK 内重命名为 `model.onnx`）。
- v0.8.0 及更早版本曾内置 `vits-icefall-zh-aishell3`（AISHELL-3 语料，Apache-2.0）；v0.9.0 起替换为 Kokoro v1.0 模型，v0.9.1 起升级为上述 Kokoro v1.1-zh 模型。
- 没有使用任何明确标注「仅限非商业用途」的语音模型（例如基于 DataBaker BZNSYP 数据集、授权为非商用的 Piper 中文模型）。Kokoro-82M-v1.1-zh 为 Apache-2.0，可用于商业与非商业用途；唯一随包的 GPL 组件为 espeak-ng 数据文件（见上表）。
- 上述 jar 与 `.so` 均为上游官方发布的未修改二进制；获取方式与 SHA-256 校验值见 [`apk/fetch-deps.sh`](apk/fetch-deps.sh)。对应源码可从各组件官网/仓库获取。
- Apache License 2.0 全文见 [`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt)；ONNX Runtime 的 MIT 许可全文见 [`LICENSES/MIT-ONNX-Runtime.txt`](LICENSES/MIT-ONNX-Runtime.txt)。
