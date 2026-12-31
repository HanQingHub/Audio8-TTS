# 声息 Audio8 — 离线 Android TTS

基于 **ONNX Runtime** 的真实端侧语音合成应用：**Audio8 TTS Preview 0.1B（INT8）** 与 **Audio8 TTS Preview 0.6B（INT4）** 均按需在线下载（分卷、断点续传、仅 Wi-Fi、空间检查、SHA-256、多源回退），APK 不内置模型权重。两款模型均通过同一套 Kotlin 推理引擎在本机完成文本 → codec tokens → 44.1 kHz 波形的全部计算，不上传文本与声音。

- 应用名 / 包名：声息 Audio8 / `com.audio8.tts`，版本 `1.1.0 (2)`
- 安装包：`dist/Audio8-TTS-1.1.0-release-debugsigned.apk`（73,762,029 字节，`minifyEnabled=false`，**使用 debug 签名**，正式上架前需换发布签名）
- SHA-256：`37cb3cccb33db06b8d513b9baf627981aa258ec5625ab2c044d6a4c2f601ea84`（12-31 21:38 重建：修复录音/生成音频杂音爆音的根因；新增音色风格系统；引擎 KV/解码缓冲复用；黑白极简 UI 与动效全面翻新）
- 支持 ABI：`arm64-v8a`、`x86_64`；`minSdk 26`（Android 8.0），`targetSdk 34`，`compileSdk 36`

> **1.1.0 更新摘要**
> - **杂音/爆音根因修复**：① `PcmWav` 读取 PCM16 时未做符号扩展，所有负半波样本被读成 +1.0～+2.0 的正向尖峰——试听/历史回放/克隆试听都会把正常音频放成半波整流的满幅噪声（`AudioTrack` 日志曾记录整段 53,248 帧全部写入）；现已按有符号 16 位读取并有回归测试。② 参考音频（录音 / 导入 / 保存编码前）统一经过 `ReferenceAudio.clean`：静音裁剪 → 去直流 → 60 Hz 高通 → 过载软限幅 → 首尾淡化 → −3 dBFS 归一，并给出「音质良好 / 音量偏小 / 检测到削波 / 近乎无声」判读；克隆页直接显示判读结果。③ 录音优先 `UNPROCESSED` 音源并逐级回退 `MIC → VOICE_RECOGNITION → DEFAULT`，采样率 `[原生, 48000, 44100]` 逐级回退，统计峰值与削波。④ 流式播放始终按引擎原生 44.1 kHz 打开 `AudioTrack`（此前误用输出采样率，非 44.1 kHz 设置时变调）；播放器增加 200 ms 预缓冲、暂停/恢复、`DEAD_OBJECT` 自动重建（最多 2 次）。
> - **专业音色系统**：新增 5 档音色风格——自然（旁路）/ 温暖 / 清晰 / 低沉 / 明亮，基于 RBJ biquad 级联均衡（双精度、流式分块状态保持，16k–48k 采样率一致），在合成结果、流式实时播放（分块 EQ + 软膝限幅）、导出 WAV 中统一生效；在合成台「声音」面板与音色库顶部可选择，高级面板同步新增第 17 项参数「音色风格」。
> - **引擎深度优化**：`copySegmentsFromTensor` 改为绝对下标逐元素拷贝（去掉每段 `duplicate` 临时数组）；decoder 复用 direct `LongBuffer` 输入与输出 `FloatArray`（含流式 `decodeWindow`），关闭引擎时释放；不修改采样/解码数学逻辑，JVM 探针对比优化前后 WAV **逐样本 bit 一致**（max diff = 0）。
> - **前端与动效翻新**：保留黑白极简与克制文案；新增页面切换方向感滑动转场、播放器入场、面板展开收起、下划线/字数颜色随状态过渡、按钮按压缩放与深度反馈、Switch/滑块/分段控件弹簧、数值变更闪动、波形完成态从左到右逐条升起并在播放时连续扫亮（带播放头光晕）、生成态呼吸点与扫描拖尾、录音态峰值保持线、历史页播放中的均衡器条、模型胶囊脉冲点与下载进度细线、克隆页参考质量提示条。
> - **音频专项测试**：新增 `AudioPipelineScenarioTest`（13 项）：6 种手机采样率的录音→清洗→WAV 往返、过载/直流/工频干扰录音、低电平与底噪不放大、静音/过短录音、7 种导入采样率→44.1 kHz、4 种导出采样率 × 5 种音色的响度/时长/削波、30 秒长录音与超长截断、12 次连续生成的确定性与相互独立、流式分块 EQ 与离线 EQ 等价、PCM16 负样本符号往返、耳机/扬声器路径按 WAV 头采样率解码。

> 交付范围说明：本工程没有可用的真机，全部设备实测都在一台 **x86_64、Android 14、4 GB 内存、无硬件音频加速的模拟器** 上完成。文末「验收与未验证边界」逐项列出了实测值、JVM 参考值与尚未真机验证的部分，请先阅读该节再评估性能数字。

---

## 1. 快速开始

```bash
# 1) 安装（任选其一）
adb install -r dist/Audio8-TTS-1.1.0-release-debugsigned.apk

# 2) 从源码构建（Windows / Linux / macOS 通用）
./gradlew :app:assembleDebug          # 产物 app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease        # 产物 app/build/outputs/apk/release/app-release.apk（debug 签名）
./gradlew :engine:test :core:test :app:testDebugUnitTest
```

- 环境要求：JDK 17、Android SDK（`platforms;android-36` 或 34+、`build-tools;34.0.0`+）、Gradle Wrapper 8.9（随工程提供）。
- 若机器上存在失效的代理环境变量（本次构建环境 `HTTPS_PROXY=127.0.0.1:7897` 不可用），先 `unset HTTPS_PROXY HTTP_PROXY` 或 `env -u HTTPS_PROXY -u HTTP_PROXY ./gradlew ...`；依赖已缓存时可加 `--offline`。
- `app/build.gradle.kts` 中 `lint { checkReleaseBuilds = false }` 是为绕开本机 SDK 的 `platform 37.0` 版本字符串导致 AGP 8.7.3 lint 崩溃（`For input string: "37.0"`）的构建配置，不影响 `lintDebug` 手动执行。
- 首次启动会申请「同意并开始使用」（本地处理说明）。0.1B（约 0.86 GB）与 0.6B（约 1.02 GB）都在模型页按需下载到应用私有目录 `files/audio8/models/<模型>`，下载与 SHA-256 校验完成后才可选用。

## 2. 功能与两款模型的真实能力

| 能力 | 0.1B（INT8，在线下载） | 0.6B（INT4，在线下载） | 实现位置 |
|---|---|---|---|
| 参数规模 | 主模型约 0.17B 参数（含 codec 等总包约 0.86 GB 权重） | 主模型约 0.6B 参数（总包约 1.02 GB 权重） | `runtime_manifest.json` |
| 语言 | 官方声明 11 种：中、英、粤、日、韩、法、德、西、意、荷、波 | 同左 | 官方模型卡 |
| Zero-shot 音色克隆 | 支持（下载包内含 `registration/codec_encoder_fp16.onnx`） | 支持（下载包内含同一编码器） | `OnnxVoiceEncoder` |
| 输出采样率 | 原生 44.1 kHz 单声道 PCM16 | 同左 | `OnnxTtsEngine` |
| 流式（边生成边解码播放） | 支持，按 `chunkFrames` 增量解码（上下文窗口 128 帧 + 1 帧保护） | 支持，同一实现 | `OnnxTtsEngine.synthesize` + `PcmPlayer.openStream` |
| 非流式（整段生成后解码） | 支持 | 支持 | 同上 |
| 默认音色 | 有（下载包内含官方 `reference_codes.npy`，参考文本「至今为止，元气火箭总共发行了两张专辑。」） | **无**；UI 标注「0.6B 不含内置默认音色」，需先克隆一个 0.6B 音色 | `Audio8Controller.resolveVoiceReference` |
| 参考音频管理 | 录制 / 导入 / 试听 / 保存 / 删除，仅存本机 | 同左；音色与模型绑定，不跨模型通用 | `VoiceStore` + `AudioFileImporter` |
| 参考音频清洗与判读 | 录音/导入/保存前统一裁剪→去直流→高通→软限幅→淡化→−3 dBFS；给出 音质良好/音量偏小/检测到削波/近乎无声 | 同左 | `ReferenceAudio` + `Audio8Controller` |
| 音色风格（听感） | 自然 / 温暖 / 清晰 / 低沉 / 明亮（均衡 + 流式软限幅，结果与导出统一） | 同左 | `TonePreset` + `ToneEqualizer` + `AudioEffects` |
| 模型许可 | Audio8 Community License v1.0（非 Apache；年营收 ≥ 200 万美元的商业使用需另行授权；再分发须保留许可与署名，禁止未经同意的冒充） | Apache 2.0 | `licenses/`、APK 资产 `assets/licenses/` |

**关于「语言选择」的如实说明**：官方导出的两份 ONNX 图都没有语言 ID 输入（`OnnxTtsEngine` 的 `SynthesisRequest` 无 language 字段，官方 Python runtime 同样如此），模型按输入文本与参考音色自动处理语言。UI 中的语言选择只用于**标注本次结果与历史记录**，合成页已写明「所选语言用于结果标注；官方 ONNX 图没有语言条件输入，实际发音由文本与参考音色决定」。没有假装成可选语言条件。

**UI 中的能力标注**：模型页支持矩阵、合成台模型卡脚注均标明两款模型在语言/克隆/44.1 kHz/流式上一致，差别仅在体积与默认音色；两款模型未下载时都不可选，无对应音色时不可合成，不会假装可用。

### 页面（1.1.0 翻新后）
- **合成台**：文本输入（0–200 字建议，清空按钮随输入淡入）、模型胶囊（脉动状态点 + 下载/校验进度细线）、音色选择、声音摘要（如「温暖 · 1.00× · 中文」）、开始/取消合成、实时声波舞台（由引擎回传的真实分块 RMS 驱动；完成态波形逐条升起，播放时从左到右连续扫亮并带播放头光晕；生成态呼吸点与扫描拖尾）、试听/停止、导出 WAV（SAF）、分享（FileProvider）、耗时与 RTF 指标卡。
- **声音面板**：顶部新增「音色风格」选择（5 个胶囊 + 5 段观感曲线 + 一句听感说明），下方为语速、音高、语言标注、流式输出。
- **音色库**：顶部「音色风格」横条；0.1B 默认音色与已保存克隆音色，试听参考（播放中显示均衡器条）、删除；无音频文件的默认音色仅可选用。
- **克隆流程**：麦克风录音（`RECORD_AUDIO` 运行时权限，音源 `UNPROCESSED → MIC → VOICE_RECOGNITION → DEFAULT`、采样率逐级回退，最长 30 s，录音态脉动计时点）或导入音频（WAV 原生解码；MP3/FLAC/M4A 等经 `MediaExtractor + MediaCodec`），试听、参考质量判读条（音质良好/音量偏小/检测到削波/近乎无声）、填写参考原文与名称、编码保存（进度写入按钮底部细线）、删除。
- **模型与下载**：硬件快照、推荐（模型/量化/大小/预计内存/预计速度/理由）、可选 CPU 基准测试、0.1B 与 0.6B 下载状态机（未下载/下载中/已暂停/校验中/已安装/加载中/失败）与进度、速度、ETA、当前源/文件、断点续传、取消、校验、重试、下载源列表（可上移/重置）。
- **历史记录**：最多 200 条，记录文本、模型、量化、音色、采样率、时长、首包、RTF、冷启动、峰值内存；试听、导出 WAV、删除、清空。
- **设置**：主题（跟随系统/浅色/深色）、仅 Wi-Fi 下载、存储占用与清理历史音频、隐私说明、版本号（连点 7 次解锁高级面板）。
- **隐藏高级面板**：17 项参数，见第 4 节。

## 3. 推理引擎（真实计算，无 mock）

### 3.1 结构
```
app/       Android UI（Jetpack Compose + Material3）、Audio8Controller（2305 行）、录音/播放、SAF/FileProvider、设置与历史持久化
engine/    纯 Kotlin/JVM：OnnxTtsEngine、OnnxVoiceEncoder、BpeTokenizer（含 Unicode 表）、Audio8PromptEncoder、TtsSampling、NumpyNpy、OnnxRuntimeSupport
core/      下载（ModelCatalog/ModelDownloadManager/HttpTransport）、硬件（HardwareSnapshot/RecommendationEngine/CpuBenchmark）、音频（WavCodec/Resampler/AudioEffects/VoiceStore）
```
- 推理：`com.microsoft.onnxruntime:onnxruntime-android:1.27.0`（JVM 单测用同版本 `onnxruntime`）。`OnnxTtsEngine(config)` 在构造时读取 `modelDir/runtime_manifest.json`、加载 `slow_ar_*`、`fast_ar_*`、`codec_decoder_fp16` 三个 ORT Session、tokenizer 与 PromptEncoder；`OnnxVoiceEncoder(config)` 打开 `registration/codec_encoder_fp16.onnx`。
- **0.1B**：混合 Mamba/Attention 结构。Prompt 由参考文本、参考音色 codes（10 层 codebook）与目标文本构成；slow/fast 自回归逐帧生成 10 个 codebook token，最后用 codec decoder 解码为 44.1 kHz 波形。官方 `onnx_runtime_0_1b_int8` 的 `runtime.py` 是移植对照。
- **0.6B**：DualAR 结构（slow 24 层 + fast 4 层）。Prompt 只含参考文本与目标文本（无内置参考 codes），fast 模型按帧展开 codebook；用 KV cache 逐 token 解码，codec decoder 同为 44.1 kHz / hop 2048。官方 `onnx_runtime/runtime.py` 是移植对照。
- 分词与 Prompt：`BpeTokenizer` 按官方 `tokenizer.json` 实现 BPE + 预切分（含 AddedToken 与 Unicode 规范化补丁表），`Audio8PromptEncoder` 构造 10 层 codebook 提示；与官方 Python 逐 token 对比的 8 项 golden 测试全部通过（0.1B/0.6B 各 51 条 prompt 零失配）。
- 采样：`TtsSampling.sample` 支持 temperature / top_p / top_k / repetition_penalty / seed（`SplittableRandom`）。
- 流式：每 `chunkFrames` 帧调用一次 decoder，窗口为最近 128 + chunkFrames 帧，保护 1 帧后把新增样本增量交给播放器；非流式在结束时一次性解码。取消通过协作式 `isCancelled` 检查，抛 `CancellationException`，不保存半成品。
- 克隆编码：`OnnxVoiceEncoder.encode(pcm, sampleRate)` 把 0.5–30 s 的任意声道单声道 PCM 重采样到 44.1 kHz、零填充到 2048 整数倍，经 codec encoder 得到 `[10][frames]` codes（值域 0..4095），存为 `codes.bin` + `reference.wav` + `meta.json`。
- 运行时配置：`RuntimeConfig(modelDir, modelKind, threads 1..8, backend CPU|NNAPI, quantization auto|INT8|INT4)`；ORT 选项 `setIntraOpNumThreads(threads)`、`setInterOpNumThreads(max(1, threads/2))`、`OptLevel.ALL_OPT`、`ExecutionMode.SEQUENTIAL`；NNAPI 走 `opts.addNnapi()`（实验性，仅当硬件探测 `nnapiAvailable` 时在 UI 可选）。显式量化与模型不匹配会被引擎拒绝（`EngineException("…不支持量化精度…")`）。

### 3.2 后端选择理由
- Android 上可用且能在无 Google 服务设备运行的稳定选项是 ONNX Runtime CPU（arm64-v8a 与 x86_64 均随 AAR 提供）。NNAPI 对动态形状/控制流算子支持有限，因此作为显式可选实验后端并在失败时给出提示与自动降级，不默认启用。
- 0.1B INT8 与 0.6B INT4 是官方发布的 ONNX 量化格式，直接加载原图，不做二次量化。
- 应用未引入 PyTorch / Python / 服务端；APK 内只有 Kotlin 代码、Compose 资源与模型资产。

### 3.3 引擎与音频管线优化（1.1.0）

- **KV/Prompt 拷贝**：`OnnxRuntimeSupport.copySegmentsFromTensor` 改为按绝对下标逐元素写入目标缓冲，去掉每段 `duplicate()` 产生的临时数组与二次拷贝；`tensorView` 直接复用底层 buffer。
- **decoder 缓冲复用**：`OnnxTtsEngine` 持有 `decodeCodesScratch: LongBuffer`（direct）与 `decodeScratch: FloatArray`，`decodeFrames(frames, reusableOutput)` 在流式 `decodeWindow` 中复用输入输出缓冲，非流式仍返回独立数组；`close()` 时释放。**未改动**采样（temperature/top_p/top_k/repetition_penalty/seed）与任何模型数学逻辑。
- **等价性验证**：优化前后用同一 JVM 探针（0.1B 非流式/流式 24/12 帧窗口、0.6B 4 帧窗口）输出 WAV，Python 逐样本比对 `identical = True`（max diff = 0）；优化后正式单测再次通过。
- **流式后处理**：流式实时播放按 44.1 kHz 打开 `AudioTrack`（`PlaybackPolicy.streamTrackRate` 恒为 44100），非「自然」音色时对每个 chunk 分块 EQ（`ToneEqualizer.processInto`，状态跨块保持）并过软膝限幅（knee 0.88 / span 0.09），「自然」且未超阈时零拷贝直通；波形振幅仍取原始样本。
- **整段后处理**：`AudioEffects.process` 顺序 pitch → speed → 音色 EQ → 首尾淡化（3 ms / 14 ms）→ 峰值归一（−1.5 dBFS）或软限幅，再重采样到导出采样率。
- **播放器**：200 ms 预缓冲后起播；生产者断流时暂停等待避免 underrun 爆点；`ERROR_DEAD_OBJECT / ERROR_INVALID_OPERATION / IllegalStateException` 触发重建 `AudioTrack` 并从断点续播（最多 2 次）；采样率回退 48000/44100。

## 4. 高级面板（17 项参数）

入口：设置页版本行连点 7 次 → 高级面板。每项显示默认值、范围、说明与生效方式；支持恢复默认、导出 JSON、导入 JSON（严格校验，越界或未知字段拒绝并给出错误）、重载引擎。写入持久化（`advanced_settings_json`）。

| 参数 | 默认 | 范围 | 生效 | 说明 |
|---|---|---|---|---|
| 模型 | 0.1B 轻量（在线下载） | 0.1B / 0.6B | 重载 | 切换会重载引擎；音色与模型绑定 |
| 推理后端 | CPU | CPU / NNAPI（实验性） | 重载 | NNAPI 仅在设备支持时可选 |
| 量化档位 | auto | auto / INT8 / INT4 | 重载 | auto 用官方精度；显式须与模型匹配（0.1B=INT8，0.6B=INT4） |
| 线程数 | 4 | 1–8 | 重载 | ORT 推理线程数 |
| 采样率 | 44100 Hz | 16000 / 24000 / 44100 / 48000 | 立即 | 非 44.1 kHz 在输出阶段重采样 |
| 语速 | 1.00× | 0.50–2.00×，步进 0.05 | 立即 | 后处理变速（保持音高的时域伸缩） |
| 音高 | 0 半音 | −12…+12，步进 1 | 立即 | 后处理升降调 |
| 音量归一化 | 开启 | 开 / 关 | 立即 | 峰值归一化到 −1.5 dBFS（并做 3 ms / 14 ms 首尾淡化） |
| 音色风格 | 自然 | 自然 / 温暖 / 清晰 / 低沉 / 明亮 | 立即 | 音色均衡（自然=旁路）；流式与整段、导出统一生效 |
| temperature | 0.70 | 0.10–2.00，步进 0.05 | 立即 | 采样温度 |
| top_p | 0.90 | 0.05–1.00，步进 0.01 | 立即 | 核采样阈值 |
| top_k | 50 | 1–200 整数 | 立即 | 每步保留的候选数 |
| repetition_penalty | 1.00 | 0.80–2.00，步进 0.05 | 立即 | 重复 token 惩罚 |
| seed | 42 | 0–4294967295 整数 | 立即 | 随机种子 |
| 分块长度 | 24 | 4–128 帧整数 | 立即 | 仅流式生效 |
| 流式输出 | 关闭 | 开 / 关 | 立即 | 分块解码播放 / 整段解码 |
| 最大帧数 | 256 | 32–1024 帧整数 | 立即 | 单次合成最大生成帧数，防失控 |

**「立即」的真实含义**：参数修改后持久化并用于**下一次**合成请求；正在运行的合成使用启动时的快照，不会被中途改写。模型/后端/量化/线程数改动会显示「需要重载引擎」横幅并提供「重载引擎」按钮。高级设置 JSON 升级为 **schema v2**（新增 `tone` 字段，必填）；读取时兼容 v1 文档并默认 `natural`，非法取值会报错并列出可选值。

**流式路径的实时后处理范围**：流式播放的实时 PCM 是引擎原生 44.1 kHz 输出，实时应用**音色风格 EQ 与软膝限幅**；语速 / 音高 / 音量归一化 / 目标采样率仍只作用于最终 WAV、历史与导出（关闭流式后对播放与导出同时生效）。

## 5. 模型下载（0.1B / 0.6B）

- **内置清单** `core/src/main/resources/model_catalog.json`：0.1B 共 12 个文件、`totalBytes = 858,086,392`；0.6B 共 11 个文件、`totalBytes = 1,015,299,481`，每个文件有大小与 SHA-256。默认源顺序 `modelscope → hf-mirror → huggingface`。
  - 0.1B 源仓库：`Edge0/audio8-TTS-0.1B-ONNX-INT8`（同样支持 ModelScope / hf-mirror / Hugging Face，下载完成后从 `files/audio8/models/0.1B` 加载，并生成默认音色）。
  - ModelScope：`https://www.modelscope.cn/models/Edge0/Audio8-TTS-Preview-0.6B-ONNX-INT4/resolve/{revision}/{path}`（国内直连，文件级 revision）
  - hf-mirror：`https://hf-mirror.com/Edge0/Audio8-TTS-Preview-0.6B-ONNX-INT4/resolve/{revision}/{path}`（国内镜像）
  - Hugging Face：`https://huggingface.co/Edge0/Audio8-TTS-Preview-0.6B-ONNX-INT4/resolve/{revision}/{path}`（官方直连，国内可能不可达）
- **可配置**：`ModelCatalog.fromJson/withSourceOrder(order, disabledSources)` 与 `ModelCatalog.json` 是唯一来源；用户可在模型页上移/重置源顺序，持久化到 `AppPrefs` 并调用 `ModelDownloadManager.setSourceOrder/setDisabledSources`。**未内置 GitHub Release 镜像源**：官方 0.6B 权重发布在 ModelScope/Hugging Face，没有对应 GitHub Release 资产；清单的 `sources` 支持任意 `{repo}/{revision}/{path}` 模板，可自行加入 GitHub 镜像条目。这里如实列出，没有伪造一个不存在的镜像。
- **下载器行为**（`ModelDownloadManager`，1411 行）：
  - 分卷：默认 `partSizeBytes = 8 MiB`，每卷 `.part` 落盘，完成后合并校验；支持跨文件续传。
  - 断点续传：HTTP `Range` + 206；对 ModelScope 的「200 + Content-Range」响应有专门处理（见源码 1024/1085 行附近）；暂停/取消/进程重启后保留分卷。
  - 源回退：文件级失败自动切换下一源，源级冷却 30 s，可禁用源；对同一文件所有源都失败才整体失败并保留已下载分卷。
  - 仅 Wi-Fi：默认开启；非 Wi-Fi 时进入 `WaitingForWifi` 暂停状态，恢复 Wi-Fi 自动继续。
  - 存储检查：启动前检查剩余空间 ≥ 剩余字节 + 64 MiB 安全余量，不足直接给出中文错误并拒绝下载。
  - 校验：每个文件完成后比对大小与 SHA-256；全部完成进入 `Verifying → Completed`，模型页可再次「校验」调用 `verifyInstalled()`，损坏文件可重新下载。
  - 下载完成后 `.install-complete` 标记；0.1B 与 0.6B 引擎分别从 `files/audio8/models/0.1B`、`files/audio8/models/0.6B` 加载。**下载完成后飞行模式下可直接合成**（模型与推理都在本机）。
- **本次实测**：对三个真实源做了逐文件 Range 探测（`.research/source_probe.json`，69 次）：hf-mirror 与 huggingface 全部文件 206 正常；ModelScope 对 JSON 文件返回 200+Content-Range（下载器已兼容）。**没有在模拟器/真机上完整下载 1.02 GB 的 0.6B 包**；下载器行为由 47 项单元测试覆盖（见第 8 节），0.6B 推理由 JVM 真实模型测试覆盖。这是本次交付的主要未验证边界之一。

## 6. 硬件检测、推荐与降级

- `AndroidHardwareDetector(context).detect()`（`/proc/cpuinfo`、`/sys/devices/system/cpu/*/cpufreq`、`ActivityManager`、`StatFs`、EGL GPU 探测、`ActivityManager.isLowRamDevice`/`getDevicesForRole` 等 NNAPI 线索）输出 `HardwareSnapshot`：ABI 列表、Android SDK/版本、总/可用内存、CPU 核心数与各核最大频率、CPU 型号、GPU vendor/renderer、NNAPI 可用性与说明、可用/总存储、64 位、可选基准分数。
- `RecommendationEngine.recommend(snapshot, ModelAvailability)`：按内存、核心数/频率、GPU/基准分数、存储空间给出推荐模型、量化、模型大小、预计峰值内存、预计速度文本、理由与降级理由；分数不足、空间不足或不可用时自动推荐 0.1B，并列出原因。
- 可选基准：`CpuBenchmark.run()` 在设备上跑固定规模浮点矩阵微基准（约 0.8 s，预热 0.15 s），输出 GFLOP/s、校验和并回写推荐；这是 CPU 合成基准，不是模型推理测速。
- **降级路径**：
  1. 启动/切换模型时 `ensureEngineBlocking(0.6B)` 失败且 0.1B 已安装 → 自动改载 0.1B 引擎并使用其默认音色完成本次合成，顶部横幅说明原因（`fallbackNotice`），当前模型切回 0.1B，用户可在高级面板手动改回；0.1B 未安装时给出明确错误，不假装降级成功。
  2. 0.1B 加载失败时不会伪造结果：给出错误并保留重试。
  3. 0.1B / 0.6B 未下载时都不能选为当前模型（提示前往模型页）；没有对应模型音色时不能合成（提示去克隆）。
- 高级面板中手动选择 0.6B / NNAPI / 量化 / 线程数后，点「重载引擎」立即按新配置重建引擎；若失败给出明确错误并允许改回。

## 7. 权限、隐私与离线

- 仅声明 3 个权限：`INTERNET`、`ACCESS_NETWORK_STATE`（仅用于 0.6B 下载与仅 Wi-Fi 策略）、`RECORD_AUDIO`（仅克隆录音时运行时申请）。文件导入/导出使用系统文档选择器（SAF），分享使用 `FileProvider`（`cache/audio8-share/`），无需存储权限。
- 合成、克隆编码、播放、历史、音色库全部在本机完成；没有分析 SDK、没有遥测、没有上传代码路径。首次使用前显示隐私门，需点「同意并开始使用」。
- 参考音频与音色（`files/audio8/voices/<id>/codes.bin`、`reference.wav`、`meta.json`）、合成 WAV（`files/audio8/output/`）、历史（`history.json`）只存应用私有目录；卸载即清除。设置页显示占用并可清理历史音频。

## 8. 验收与未验证边界

### 8.1 构建与测试（1.1.0 最终源码，全部通过）

| 项目 | 结果 |
|---|---|
| `:core:test :engine:test :app:testDebugUnitTest --rerun-tasks` | **201 tests，0 failures，0 errors，1 skipped**（NumpyNpyTest 中依赖本机 numpy 环境的一项），14 个测试类 |
| `:app:assembleRelease` | BUILD SUCCESSFUL（最终源码，`dist/Audio8-TTS-1.1.0-release-debugsigned.apk`，73,762,029 字节） |
| `adb install -r dist/Audio8-TTS-1.1.0-release-debugsigned.apk` | Success（模拟器 emulator-5554，versionCode=2 / versionName=1.1.0；旧版 v1 设置自动迁移到 schema v2） |
| release 包冷启动并载入 0.1B | 成功（`Audio8Application ready in 152 ms`） |
| release 包真实合成（温暖音色，非流式） | 成功：1.207 s / 44.1 kHz / 峰值 0.8414（−1.5 dBFS）/ 削波 0.000% / 首尾为 0（`screenshots/v1.1/05_result_warm_tone.png`） |
| 试听回放 | `AudioTrack: stop(15): called with 53248 frames delivered`，与 WAV 帧数一致（53,248 帧 = 1.207 s），无异常 |
| 导入削波参考 → 判读 → 编码保存 | 判读显示「检测到削波 · 建议重录」；保存后 `reference.wav` 由 24 kHz / 峰值 1.000 / 削波 54.43% / 直流 +0.604 变为 44.1 kHz / 峰值 0.7079 / 削波 0.00% / 直流 0 / 首尾为 0，编码后界面显示「音质良好」 |

测试明细（1.1.0）：`AudioPipelineScenarioTest 13`（新增）、`AppSettingsCodecTest 32`（+3）、`AudioEffectsTest 9`、`ReferenceAudioTest 7`（新增）、`ResamplerTest 9`、`TonePresetTest 9`（新增）、`VoiceStoreTest 14`、`WavCodecTest 18`、`ModelDownloadManagerTest 47`、`HardwareRecommendationTest 20`、`HardwareSnapshotAndBenchmarkTest 7`、`OnnxEngineRealModelTest 4`（真实权重，JVM 桌面，本次执行通过）、`TokenizerParityTest 8`（官方 golden）、`NumpyNpyTest 4`（1 skipped）。`OnnxEngineRealModelTest` 需要 `.research/models`（不随工程分发；可用 `-Daudio8.models.dir=<dir>` 指定），缺失时会 `Assume` 跳过——本次运行中它确实执行并通过（4/4）。

`AudioPipelineScenarioTest` 覆盖矩阵：6 种手机采集采样率（16k / 24k / 32k / 44.1k / 48k / 96k）的语音→裁剪→清洗→WAV 往返（峰值 ≤ −3 dBFS、零削波、边缘归零、判读 GOOD）；过载+直流+50 Hz 干扰的录音被判读 CLIPPED 并清洗为无削波、去直流、幂等；低电平录音判读 LOW 并提升到 −3 dBFS，底噪不被放大；静音判读 SILENT、过短录音低于 0.5 s 契约；7 种导入采样率统一为 44.1 kHz 且时长/峰值正确；4 种导出采样率 × 5 种音色的时长、峰值 ≤ 1、零削波与 PCM16 往返；30 s 长录音、45 s 导入被截到 30 s；12 次连续生成（音色 × 语速 × 音高 × 采样率交叉）全部有限、无削波、时长符合预期，重复两遍逐样本一致；流式分块 EQ 与离线 EQ 在未触限幅区等价（误差 < 1e-4）、限幅上界 ≤ knee+span；`PlaybackPolicy.streamTrackRate` 恒 44100（与 `OnnxTtsEngine.SAMPLE_RATE` 一致）、`streamDurationMs(44100) == 1000`；PCM16 负样本往返保留符号（防回归）；耳机/扬声器路径按 WAV 头采样率解码。

### 8.2 设备实测（x86_64 Android 14 模拟器，4 GB RAM，纯软件模拟，无硬件音频）

| 指标 | 实测值（模拟器） | 说明 |
|---|---|---|
| 应用进程启动到 `Audio8Application ready` | 首次安装后约 1.9 s；最终重建包再次冷启动约 12.5 s（`Displayed … +14s457ms`） | 软件模拟器耗时波动大，仅说明进程可正常启动；此时 0.1B 引擎仍在后台异步加载 |
| 冷启动（进程启动 → 首次合成完成） | 757,938 ms（约 12.6 分钟） | 模拟器无 KVM 硬件加速、单次矩阵运算极慢；**不代表真机** |
| 0.1B 引擎加载 `loadMs` | 6,818 ms | 仅引擎构造；模拟器 |
| 首次合成延迟（流式，按下合成 → 首个非空音频块） | 63,032 ms / 65,252 ms（两次） | 含首次引擎加载与 prefill |
| 流式总耗时 / 输出 | 695,065 ms → 71 帧 / 3.297 s；944,848 ms → 71 帧 / 3.297 s | 英文短句「Audio8 runs offline on your phone.」 |
| RTF（总耗时 / 音频时长） | 210.8 / 286.6（模拟器） | 远大于 1，模拟器不可用于评估实时性 |
| 峰值内存 `VmHWM` | 1,641,787,392 B（约 1.53 GiB）/ 1,867,202,560 B（约 1.74 GiB） | `/proc/self/status` 高水位；两次分别对应冷/热运行；`dumpsys meminfo` TOTAL PSS 约 820 MB |
| 飞行模式合成 | 开启飞行模式（`airplane_mode_on=1`，网络不可达）后成功生成 3.297 s WAV（`screenshots/05_airplane_offline_metrics.png`） | 证明合成不依赖网络 |
| 取消合成 | 中途取消后显示「已取消」，无残留输出（`screenshots/06_cancelled.png`） | |
| 输出 WAV 质量 | 单声道 PCM16 44.1 kHz，145,408 帧 = 3.297 s，RMS ≈ −14.75 dBFS，峰值 29,204 / 32,767 | `docs/sample_emulator_en_0.1b.wav`（该文件为修复内置音色参考码字节序前的旧录音，仅作历史对照） |
| **0.6B 全量下载（设备）** | ModelScope 主源下载 11 个文件 1,015,299,481 字节（约 13 分钟）；中途暂停后从 198.87 MB 续到 204.58 MB，未从零重下；完成后提示「已安装并通过校验 · 全部 11 个文件已通过大小与 SHA-256 校验」 | `screenshots/18_device_download_06b_verified.png`、`19_device_download_06b_paused.png` |
| **0.6B 克隆编码（设备）** | 导入 `ref_zh.wav`（4.72 s，SAF 选文件）→ 填写参考原文与音色名 → 0.6B `codec_encoder` 编码并保存：`codes.bin` 2056 字节、`reference.wav` 226,574 字节、`meta.json` 绑定 0.6B 指纹，耗时约 20 s | `screenshots/20_device_clone_06b_saved.png` |
| **0.6B 克隆音色合成（设备）** | 文本「今天天气不错，我们一起去公园散步吧。」流式合成完成：67 帧 / 3.111 s / 44.1 kHz PCM16；历史记录 `totalMs` 67,432、`firstAudioMs` 26,313、`rtf` 21.68、`peakMemoryBytes` 2,441,412,608（VmHWM）；合成期间 `dumpsys meminfo` Native Heap ≈ 2.0–2.1 GB、TOTAL PSS ≈ 2.0–2.2 GB | `screenshots/21_device_clone_06b_synthesis_result.png`、`docs/sample_emulator_zh_0.6b_cloned.wav`（RMS −15.8 dBFS，峰值 0.891） |
| **0.6B 切换 ANR 修复** | 首次切到 0.6B 时主线程 `runBlocking` 等推理线程导致 ANR；改为 `withContext(Dispatchers.IO)` 后重建安装，切换与后续合成都无 ANR（`Audio8Application ready in 192 ms`） | `.research/buildlogs/app_r11.log` |

**JVM 桌面参考数据**（`OnnxEngineRealModelTest` 在本机 CPU 上的日志，仅说明引擎本身的量级，不是手机成绩）：0.1B 非流式生成 4 帧（186 ms 音频）总耗时约 1.4 s（RTF ≈ 7.7，含加载时 14.3 s）；流式 8 帧（372 ms 音频）总耗时约 12.6 s，首包约 10.9 s；0.6B 非流式 3 帧（139 ms）总耗时约 1.1 s（RTF ≈ 8），流式 8 帧总耗时约 2.9 s、首包约 1.2 s；克隆编码 1.5 s 音频 → 33 帧约 1.3 s（另有 6.5 s 加载）。**手机端 RTF/首包延迟尚未在 arm64 真机测量**，不应把以上任何数字当作真机性能承诺。

引擎复用优化后的 JVM 临时探针（同输入两次运行，`threads=4`，加载不计入）：0.1B 首次 prefill 4518 ms / 生成 4 帧 251 ms / 总计 4988 ms，第二次 prefill 312 ms / 总计 739 ms（优化前同机为 5158/310/5667 ms 与 329/247/800 ms）；0.6B 首次 prefill 332 ms / 生成 2 帧 111 ms / 总计 563 ms，第二次 prefill 246 ms / 生成 2 帧 84 ms / 总计 442 ms。两次运行的 CODES/音频哈希与优化前完全一致（0.1B `1249c5e31b9cc02b / 5e0c3fb49233e1db`，0.6B `4916093b0a34126f / 4af43d04fcd21092`）。克隆编码探针：本应用 Kotlin 编码器对 `ref_zh.wav`（4.73 s → 10×102 码）与官方 Python `codec_encoder_fp16.onnx` 的输出逐元素一致（0/1020 差异）。

### 8.3 已实现并验证的路径 vs 未在真机端到端验证的部分

| 功能 | 状态 |
|---|---|
| 0.1B 真实推理：非流式/流式/取消/音频后处理/历史/WAV 导出 | 模拟器实测通过（当时 0.1B 仍随 APK 内置）；引擎 JVM 单测通过 |
| 0.1B 改为在线下载（清单/Bundle 下载状态机/移除 APK 资产/默认音色从下载目录读取） | 清单 `bundled=false`、APK 不含 `assets/models`（73.7 MB）、169 项单测通过、release 构建通过；**未在模拟器/真机完整下载 0.86 GB 的 0.1B 包，也未查看新下载 UI 页面** |
| 0.6B 真实推理：流式合成 / 克隆编码 | 模拟器端到端通过：ModelScope 全量下载→校验→切换加载→克隆编码→克隆音色流式合成 3.111 s（见 8.2）；0.6B 非流式在模拟器未单独点测（JVM 真实权重单测覆盖） |
| 下载器：分卷/续传/Range/多源回退/仅 Wi-Fi/空间检查/SHA-256 | 47 项 JVM 单元测试通过；三个真实源逐文件探测通过；**模拟器实测 ModelScope 全量下载 + 暂停续传 + 逐文件 SHA-256 通过**；备用源自动切换仅在 JVM 测试验证（模拟器未人为打断主源） |
| 克隆页：导入/试听/编码/保存 | 模拟器实测：SAF 选文件导入 `ref_zh.wav`、ADBKeyboard 注入原文与音色名、0.6B 编码保存成功并出现在合成台音色选择器；**真实麦克风录音（包括设备原生采样率与回退路径）、删除音色、录音回放听感未逐项点测**（模拟器无可用声卡输入）；控制器与 VoiceStore 14 项单测通过 |
| 试听/流式播放与录音 | 模拟器以 `-no-audio` 启动，`AudioTrack` 立即消耗完全部缓冲；1.1.0 实测试听整段 1.207 s 音频时 `AudioTrack` 收到全部 53,248 帧（修复前因 PCM16 符号 bug 负半波变为满幅尖峰，是「杂音爆音听不了」的主因）；**真实麦克风录音（`UNPROCESSED` 音源、采样率回退、峰值/削波统计）与扬声器/耳机真实听感仍未在真机验证**，需要真机复核 |
| 1.1.0 录音/导入清洗与判读 | 模拟器实测：导入削波参考（24 kHz、54.43% 削波）→ 判读「检测到削波 / 建议重录」→ 保存后参考被清洗为 44.1 kHz / −3 dBFS / 零削波 / 零直流，编码后显示「音质良好」；真实麦克风录音路径的清洗由同一 `ReferenceAudio.clean` 完成，JVM 场景测试覆盖 6 种采样率与过载/低电平/静音/长录音 |
| 1.1.0 音色风格 | core 单测覆盖 5 档 × 4 种采样率频响与流式分块一致性；模拟器实测「温暖」合成与试听（结果 1.207 s / 峰值 0.8414 / 重心 697 Hz / >4 kHz 能量 0.00%），UI 胶囊、曲线、摘要与音色库横条截图见 `screenshots/v1.1/` |
| NNAPI 后端 | 代码路径存在并在设备探测为可用时开放；**未在支持 NNAPI 的真机验证**，默认关闭 |
| 硬件推荐/基准/降级 | 推荐与硬件单测通过；0.1B 加载失败降级的代码路径在开发过程中曾实际触发并修复（API 兼容性与正则问题）；**0.6B 加载失败自动降级 0.1B 的端到端场景未在真机触发验证** |
| 深色模式、无障碍 | 深色主题代码与语义标签已实现；截图均为浅色；未做 TalkBack 实机走查 |
| 0.6B 包 SHA-256 | 模拟器经 ModelScope 全量下载后，下载器逐文件校验大小与 SHA-256 全部通过（清单 1,015,299,481 字节） |

## 9. 关键截图

| | |
|---|---|
| ![隐私门](screenshots/01_privacy_gate.png) 首次使用说明 | ![首页](screenshots/02_studio_loaded.png) 合成台（最终 release 包） |
| ![流式波形](screenshots/03_streaming_waveform.png) 流式合成中：实时振幅驱动声波环 | ![结果指标](screenshots/04_result_metrics.png) 结果与性能指标 |
| ![飞行模式](screenshots/05_airplane_offline_metrics.png) 飞行模式下合成成功 | ![取消](screenshots/06_cancelled.png) 取消合成 |
| ![音色库](screenshots/07_voices.png) 音色库 | ![克隆](screenshots/08_clone.png) 克隆流程 |
| ![模型与推荐](screenshots/09_models_recommendation.png) 硬件快照与推荐 | ![下载](screenshots/10_models_reasons.png) 下载管理与源列表 |
| ![历史](screenshots/11_history.png) 历史记录 | ![设置](screenshots/12_settings.png) 设置 |
| ![隐私与存储](screenshots/13_settings_privacy_storage.png) 隐私说明与存储 | ![高级面板](screenshots/14_advanced_top.png) 高级面板（隐藏） |
| ![高级参数](screenshots/15_advanced_parameters.png) 高级参数范围与说明 | ![release 合成](screenshots/16_release_build_synthesis.png) 最终 release 包真实合成完成 |
| ![语言标注说明](screenshots/17_language_note_release.png) 语言选择的如实说明 | |
| ![0.6B 下载校验](screenshots/18_device_download_06b_verified.png) 0.6B 经 ModelScope 全量下载并通过 SHA-256 校验 | ![下载暂停](screenshots/19_device_download_06b_paused.png) 0.6B 下载中途暂停（续传不清零） |
| ![克隆保存](screenshots/20_device_clone_06b_saved.png) 0.6B 真实克隆编码并保存音色 | ![克隆合成结果](screenshots/21_device_clone_06b_synthesis_result.png) 0.6B 用克隆音色流式合成完成（67 帧 / 3.111 s） |
| ![历史指标](screenshots/22_device_history_06b_metrics.png) 历史记录中的 0.6B 克隆合成指标（总耗时 / 首包 / RTF / 峰值内存） | |

截图中 `01/03/04/06/11/14/15` 取自开发期 debug 包（界面与最终版相同，仅语言说明文案在最终版更正）；`02/16/17` 与 `05/07/08/09/10/12/13` 为最终调试包/发布包实机截图；`18–21` 为 08:37 重建的 release 包（`dist/` 内同一文件）在模拟器上的 0.6B 实测截图。

### 9.1 v1.1.0 截图（release 包，模拟器，`screenshots/v1.1/`）

| | |
|---|---|
| `01_studio_warm_typed.png` 合成台：温暖 · 1.00× · 中文、清空按钮、已输入文本 | `02_sound_sheet_natural.png` 声音面板：音色风格 5 档 + 自然曲线 |
| `03_sound_sheet_warm.png` 温暖被选中：曲线变为低频抬升、高频收敛 | `04_generating_scan.png` 生成中：预编码 0 帧 + 扫描拖尾 |
| `05_result_warm_tone.png` 结果页：波形升起完成、1.21 s、试听/导出/分享 | `06_result_playing.png` 播放中：波形扫亮到播放头并带光晕 |
| `07_voices_tone_strip.png` 音色库顶部音色风格横条 | `08_history.png` 历史记录 |
| `09_clone_empty.png` 克隆页空态 | `10_clone_clipped_warning.png` 导入削波参考后显示「检测到削波 建议重录」 |
| `11_clone_encoding.png` 编码中：按钮内进度细线，「音质良好」 | `12_result_cleantest_voice.png` 用重新清洗编码的音色合成完成 |
| `13_clone_saved_landing.png` 保存音色后回到合成台 | |

## 10. 目录结构与复现实验

```
app/                    Android 应用模块（源码、资源；不内置模型权重，0.1B 与 0.6B 均在线下载）
engine/                 推理引擎（纯 Kotlin/JVM，可独立测试）
core/                   下载、硬件、音频处理、音色存储
dist/                   最终 release APK
docs/                   模拟器真实合成样例 WAV
screenshots/            关键页面截图（模拟器实拍；`mono/` 为黑白主题过程截图，`v1.1/` 为 1.1.0 翻新后截图）
licenses/               模型许可文本（0.1B 社区许可全文）
scripts/build_model_catalog.py   生成模型清单（大小/SHA-256/源 revision）
.research/              开发期资料：官方参考实现、模型权重、探测记录、构建日志（不参与 Gradle 构建；体积大，可按需删除）
```

- 模型权重来源：Hugging Face / ModelScope `Edge0/audio8-TTS-0.1B-ONNX-INT8` 与 `Edge0/Audio8-TTS-Preview-0.6B-ONNX-INT4`，官方推理代码 `Audio8-AI/Audio8_TTS`（`onnx_runtime_0_1b_int8` 与 `onnx_runtime`）。本工程的 Kotlin 引擎是对这两套官方 Python runtime 的独立移植。
- 复现测试：`./gradlew :engine:test :core:test :app:testDebugUnitTest`；引擎真实模型测试需要本机存在 `.research/models/{0.1B,0.6B}`（见 `OnnxEngineRealModelTest` 的查找逻辑）。
- 复现模拟器：AVD `avd34`（Android 14 x86_64），`adb install -r` 后按第 1 节操作；性能数据见 8.2，注意模拟器数字不代表真机。

## 11. 已知限制与风险

1. **无 arm64 真机实测**：性能验收（冷启动、首包、RTF、峰值内存）目前只有软件模拟器与 JVM 数据；真机上的内存峰值可能不同（尤其 0.6B 约 1.7 GB 预计峰值可能触发中低端设备杀进程，这正是推荐引擎把它导向 0.1B 的原因）。
2. **0.6B 仅在模拟器完成端到端实测**：已在一台 x86_64 软件模拟器上完成 ModelScope 全量下载（约 13 分钟）、暂停续传、逐文件 SHA-256、切换加载、克隆编码与克隆音色流式合成（3.111 s，RTF 21.68）；arm64 真机上的下载/加载耗时与内存峰值未知。ModelScope 返回 200+Content-Range 的 JSON 文件行为已在下载器中兼容并有测试。
3. **流式播放不做实时语速/音高/归一化/重采样**：这些后处理只作用于最终 WAV 与历史结果；实时播放为原生 44.1 kHz，并实时应用音色风格 EQ 与软膝限幅。
3.1 **旧版遗留的克隆音色需要重新克隆**：1.1.0 之前保存的克隆音色，其 `codes.bin` 由未清洗的原始参考音频编码（如 1.0.0 在过载麦克风下录到的削波方波），即使 1.1.0 修复了播放与清洗，旧 codes 本身仍可能带有噪声型声线；请在克隆页重新录制或导入干净参考后保存新音色。1.1.0 起录音/导入/保存三处都会清洗并显示参考质量判读。
4. **默认音色不可试听**：0.1B 模型包只有 `reference_codes.npy`（无参考 WAV），官方引擎契约也没有「codes → 音频」解码接口，因此默认音色只可用于合成，试听按钮对它是禁用的；克隆保存的音色可以试听。
5. **release 包使用 debug 签名**：可直接安装，不适合正式发布；上架前请在 `app/build.gradle.kts` 配置自己的 release keystore。
6. **0.1B 许可不是 Apache 2.0**：是 Audio8 Community License v1.0，商用有年营收门槛与署名/负责任使用要求；若产品化请阅读 `licenses/Audio8-Community-License-v1.0.txt`。APK 已内置该许可文本作为资产。
7. **GitHub Release 镜像未配置**：官方 0.6B 权重不在 GitHub Release；清单格式支持自行添加源。
8. **模拟器启动耗时**：纯软件模拟器上应用冷启动到首页约 20 s、首次合成约 12 分钟，只用于功能验证。
9. **0.1B 在线下载未设备实测**：0.1B 已从 APK 内置改为与 0.6B 相同的在线下载流程；下载器与清单由单元测试覆盖，但本次没有在设备上完整下载 0.1B 包，模型页/模型 Sheet 的新下载状态与「首次安装后下载 0.1B」流程未做界面实测。首次启动若未下载模型，合成按钮会引导到模型页。
