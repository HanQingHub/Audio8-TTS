# 声息 Audio8 — 离线 Android TTS

基于 **ONNX Runtime** 的真实端侧语音合成应用：**Audio8 TTS Preview 0.1B（INT8）** 与 **Audio8 TTS Preview 0.6B（INT4）** 均按需在线下载（分卷、断点续传、仅 Wi-Fi、空间检查、SHA-256、多源回退），APK 不内置模型权重。两款模型均通过同一套 Kotlin 推理引擎在本机完成文本 → codec tokens → 44.1 kHz 波形的全部计算，不上传文本与声音。

- 应用名 / 包名：声息 Audio8 / `com.audio8.tts`，版本 `1.2.3 (6)`
- 安装包：`dist/Audio8-TTS-1.2.3-release-debugsigned.apk`（63,836,486 字节，`minifyEnabled=true` + `isShrinkResources=true`，**使用 debug 签名**，正式上架前需换发布签名）
- SHA-256：`28b38807ebb6ad9473ec5241a862267517b8617dcb52fd1b76373252138f7340`（1.2.3：内置录音权限与空录音修复、设置页字号阶梯统一；引擎与启动性能与 1.2.2 相同）
- 支持 ABI：`arm64-v8a`、`x86_64`；`minSdk 26`（Android 8.0），`targetSdk 34`，`compileSdk 36`

> **1.2.3 更新摘要（本轮最新，全部构建与 245 项单测通过）**
> - **内置录音：权限核对补齐**：控制器把运行时权限探针（`permissionCheck`）注入 `PcmRecorder`，`onStartRecording` 与每次打开音频源前都核对 `RECORD_AUDIO`；未授权时 `start()` 直接抛 `PERMISSION_DENIED`（不再创建只会回零的录音对象），录音中/停止时的权限失败也映射为「麦克风权限未开启 · 重试 / 系统设置」状态，而不是一条含混的错误文案或空参考音频。
> - **失效音源自动回退（修复“录的音是空的”）**：音源按 `UNPROCESSED → MIC → VOICE_RECOGNITION → DEFAULT`（采样率 `原生 → 48000 → 44100`）逐个探测；某音源连续 500 ms 只返回数字静音（部分机型接受 `UNPROCESSED` 但并未真正开启麦克风时就会这样），立即丢弃这段静音并切换到下一个候选（同采样率优先，总探测上限 1.5 s，最后一个候选始终保留捕获），因此真机不会再因首选音源假死而保存一条无声参考。
> - **设置页字体字号统一**：删除「应用更新」区 28sp 等宽大号版本号与 12sp 眉题，改为与设置行一致的「当前版本 16sp Medium + 版本值 14sp + 检查更新按钮」单行；「关于」的 0.1B / 0.6B 许可行由 14sp 事实行改为 16/14 设置行；「版本」行值由等宽 14sp Normal 改为 14sp Medium，与其它行值完全一致；「外观」「更新策略」分段控件由 compact（14sp）改为标准（16sp SemiBold），与高级参数页分段控件同字号同高；更新卡片状态标题与下载字节/速度由 12sp 等宽改为 14sp（中文标题改用无衬线 Medium）；许可详情 Sheet 小标题 14→16、许可正文 12→14 等宽；高级参数导入提示 12sp 等宽→12sp 无衬线；`UpdateSheet` 状态眉题 12sp→14sp、旧版本对照 12→14。
> - **实测（emulator-5554，Android 14 x86_64）**：v1.2.3 release 包覆盖安装→撤销 `RECORD_AUDIO` → 克隆页点录音弹出系统权限对话框（「Allow 声息 Audio8 to record audio?」）→ 允许后进入录音态并计时 → 停止后生成参考音频（12.4 s，「近乎无声，建议重录」，模拟器无麦克风输入）；设置页浅色/深色实拍见 `screenshots/v1.2.3/`。

> **1.2.2 更新摘要（历史版本）**
> - **引擎会话加载提速**：slow / fast / decoder 三个 ONNX 会话并行初始化，decoder 懒加载并与 prefill/生成重叠；全图优化结果持久化到模型目录旁的 `<model>.<sig>.opt.onnx`（签名含 ORT 版本、后端与模型文件版本），下次启动跳过数秒图优化，损坏自动回退重建。0.1B 引擎冷加载 13,776 ms → 1,036–1,083 ms，0.6B 10,310 ms → 1,871–1,962 ms（详见 3.4）。
> - **前缀状态与分词器缓存**：0.1B / 0.6B 的目标文本无关参考音色前缀状态（KV / Mamba 缓存）持久化到 `files/audio8/engine-cache/prefix/`（CRC32 校验、原子改名、LRU 上限）；`tokenizer.json` 编译结果缓存到 `engine-cache/tokenizer.<tag>.bin`，分词器加载 486–521 ms → 26–38 ms。新进程首次合成 0.1B 10,959 ms → 1,120–1,204 ms，0.6B 1,695 ms → 720–865 ms。
> - **流式解码流水线与热路径**：流式 chunk 解码在独立 FIFO 工作线程与生成并行；批量 direct buffer 拷贝、预计算输出名、双 feed map、nucleus 采样快路径。输出 codes/audio 与优化前逐项 golden 哈希一致，采样逻辑与官方流式窗口语义未改动。
> - **主线程启动去阻塞**：`Application.onCreate` 只构造 controller 并投递 IO 协程；模型目录解析、SharedPreferences 首次读盘、历史/音色扫描、安装检查、更新自检全部移出主线程并并行；启动 SHA-256 全量复核延后 12 s 且避开合成/加载；`Audio8Application ready` 128.5 ms → 20 ms（6.4×）。
> - **R8 发布构建**：开启代码压缩与资源裁剪，`classes.dex` 32.3 MB → 2.99 MB，APK 73.86 MB → 63.84 MB；模拟器实测冷启动、引擎加载、前缀与分词器缓存落盘、UI 渲染全部正常。
> - **测试**：`:engine:test :core:test :app:testDebugUnitTest` 共 245 项通过、0 失败（另 2 项按条件跳过：既有 `NumpyNpyTest` 1 项与手动基准 `EnginePerformanceBenchmarkTest` 1 项）；新增 `TtsSamplingEquivalenceTest` 300 组随机分布逐位等价测试。

> **1.2.1 更新摘要（历史版本）**
> - **字体与字号阶梯统一**：`Type.kt` 重写为严格 6 档字号（12 / 14 / 16 / 20 / 28 / 36 sp）与 3 档字重（Normal / Medium / SemiBold），字距全部归零；清除 24 处 `.copy(fontSize = …)` 就地覆盖与 `buttonStrong`/`editorBody`/`display` 旧样式。无衬线体只用于界面文案，等宽 tabular 数字只用于时间、数值与参数读数。
> - **控件尺寸 token 化**：主/次按钮统一 52dp 高；图标按钮只有 44dp（20dp 图标）与 36dp（16dp 图标）两档；分段控件内高 36 / 44dp；列表行 72dp、设置行 56dp、sheet 行 64dp；顶栏与底栏 56dp；对话框/Sheet 圆角 32dp；页边距 20dp；圆角只有 16 / 24 / 28 / 32 四档，间距只有 4 / 8 / 12 / 16 / 24 五档（`Dimens.kt` 新增 `spaceXS…XL`、`radiusSmall/Control/Card/Sheet`、`touchMin`、`buttonHeight`、`controlCompact`、`rowHeight`、`listRowHeight`、`sheetRowHeight`、`iconButton`、`icon` 等 token）。
> - **布局修复**：设置页「外观」「更新策略」两行的分段控件此前 `fillMaxWidth` 占满整行并挤掉左侧标签，现统一为「标签在上、全宽分段控件在下」，与高级参数页 `ParamSegmentRow` 一致。
> - **设计红线不变**：黑白极简、无外框卡片、无直角、能用动效说明就不写解释文字；模型采样逻辑、`AppSettings` schema v2 与克隆回跳未改动。
> - **自动更新实测**：v1.2.0 覆盖安装包在模拟器上通过应用内「检查更新」发现 v1.2.1 → 下载 → 大小与 SHA-256 校验 → 跳转系统安装器 → 安装升级到 1.2.1（详见 8.1）。

> **1.2.0 更新摘要**
> - **极简去框、去直角、去解释文字**：主界面移除外框卡片、四角括线、hairline 分隔线与功能说明段落；分段器、按钮、开关轨道、滑块游标、进度与波形柱全面圆角/圆形化（`CircleShape` + 圆头柱），仅保留黑白灰 `fg`/`bg`/`tonal` 色阶，`danger` 仅用于错误、削波与破坏性操作；图标与图形按钮补齐不可见中文 `semantics` `contentDescription`。
> - **合成台与底部胶囊导航**：底部三 tab 改为悬浮 `CircleShape` 胶囊，内部实心药丸由 `Animatable` + `spring` 平滑滑动并反色文字；二级页 push/pop 带视差位移与淡入淡出。编辑器改为无边框开放输入，只有文字时才淡入纯数字字数与圆形清空钮；中央 62dp 大圆钮在结果就绪态恒为播放/停止（外圈进度圆弧 + 完成涟漪），文字修改后在右侧「重新合成」圆钮弹出小圆点提示（无文字提示）；波形支持点按/拖动 seek（圆点播放头 + 光晕 + 悬浮时间胶囊），右上角保留 `Share` 与详情 `More` 小圆钮。
> - **用动效替代文字说明**：声音面板改为 5 枚等宽音色胶囊 + 按真实 RBJ biquad 频响计算并弹簧形变的曲线（带巡航光珠，`ToneCurveMorph`）+ 语速节奏胶囊预览与音高正弦波预览；克隆参考音质用 7 根能量胶囊 `QualityMeter` 表达电平与削波；高级参数主页面只留胶囊分段器、数值胶囊与滑块，点参数旁 `ⓘ` 小圆钮才弹出带专属动效图形的圆角面板（17 种 `ParamVisualizer`，仅含范围/默认值/生效方式三行事实行，无段落解释文字）；NNAPI 不可用提示收敛为一行 tonal 小胶囊；版本行连点改为 7 个依次点亮的小圆点。`TonePreset.hint` 与 `ReferenceQuality.advice` 字段在数据模型中原样保留，未删除。
> - **图标几何与交互细节修复**：修复 `Icons.kt` `circle()` 第二段相对圆弧的 `dx` 符号（应为 `-2r` 而非 `+2r`），一次性修复 `Info` 外圈、`Settings` 滑杆圆钮与 `Share` 三节点圆此前只画上半拱的问题；修复合成文本首尾空格与 `result.text`（控制器已 `trim`）不一致导致合成完成后中央大圆钮不切换为播放的问题。新增 `PlaybackPolicy.seekWindow` 波形定位切片与播放器繁忙（`PLAYER_BUSY`）150 ms 自动重试一次。
> - **1.1.0 音频与引擎修复全部保留**（未改动模型采样逻辑）：
>   - **杂音/爆音根因修复**：① `PcmWav` 负半波按有符号 16 位读取（修复半波整流噪声）并带回归测试；② 参考音频（录音/导入/保存编码前）统一 `ReferenceAudio.clean`（静音裁剪 → 去直流 → 60 Hz 高通 → 软限幅 → 首尾淡化 → −3 dBFS 归一）；③ 录音优先 `UNPROCESSED` 音源并逐级回退、采样率逐级回退；④ 流式 `AudioTrack` 固定引擎原生 44.1 kHz，含 200 ms 预缓冲、暂停/恢复、`DEAD_OBJECT` 自动重建。
>   - **专业音色与引擎优化**：5 档 `TonePreset`（自然/温暖/清晰/低沉/明亮，RBJ biquad 双精度分块状态保持）覆盖结果、流式播放与导出；`copySegmentsFromTensor` 绝对下标逐元素拷贝、decoder 复用 direct `LongBuffer` 与 `FloatArray`（关闭引擎时释放）；JVM 探针对比优化前后 WAV 逐样本 bit 一致（max diff = 0）。
>   - **音频专项测试**：`AudioPipelineScenarioTest`（13 项）继续覆盖 6 种手机采集采样率、过载/直流/工频干扰、低电平与底噪、静音与过短录音、7 种导入采样率、4 种导出采样率 × 5 档音色、30 s 长录音与 45 s 截断、12 次连续生成确定性与相互独立、流式分块 EQ 与离线 EQ 等价、PCM16 负样本符号往返、耳机/扬声器 WAV 头采样率解码。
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
adb install -r dist/Audio8-TTS-1.2.3-release-debugsigned.apk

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

**关于「语言选择」的如实说明**：官方导出的两份 ONNX 图都没有语言 ID 输入（`OnnxTtsEngine` 的 `SynthesisRequest` 无 language 字段，官方 Python runtime 同样如此），模型按输入文本与参考音色自动处理语言。UI 中的语言选择只用于**标注本次结果与历史记录**（声音面板中以小标签「标注语言」标明用途，不在主界面堆叠解释文字；官方 ONNX 图没有语言条件输入，实际发音由文本与参考音色决定）。没有假装成可选语言条件。

**UI 中的能力标注**：模型页与模型详情保留硬件/规格事实行；合成台主界面不堆叠说明文字，仅通过模型胶囊圆点、行内禁用态与必要弹窗/错误提示表达可用状态；两款模型未下载时都不可选，无对应音色时不可合成，不会假装可用。

### 页面（1.2.0 极简胶囊与动效重构后）
- **合成台**：顶部 `ModelCapsule`（状态圆点 + 精度胶囊 + 右箭头）与右上设置滑杆圆钮；音色/声音两行无分隔线选择行（右侧值加粗 + 15dp 小箭头）；开放编辑器（17sp，占位「输入要合成的文字」，纯数字字数与圆形清空钮）；中央波形舞台无框，左上 `StudioStatusOrb` 状态圆点动画（待机呼吸、生成中转弧、完成打勾），右上等宽时间读数与 `Share`/`More` 圆钮；完成态真实波形 + 圆点播放头扫亮，待机态圆头胶囊点阵缓慢呼吸，生成态圆头柱与扩散涟漪；底部三圆钮 Dock（导出 / 播放或合成或取消 / 旋转重合成）与悬浮胶囊底栏。
- **声音面板**：5 枚等宽音色胶囊 + `ToneCurveMorph` 真实频响曲线与巡航光珠；语速配疏密跳动的胶囊预览、音高配正弦波频率预览；「标注语言」胶囊组与「流式输出」开关。
- **音色库**：顶部 5 音色药丸横条；列表行为圆角 tonal 选中底 + 圆形试听钮（播放中反色带进度圆弧，无参考 WAV 的默认音色用柔和 `tonal` 底禁用而非深灰）+ 名称与简短元信息（「默认」「克隆 · 3.3 s」）+ `More` 菜单；右上 `+` 新建音色与设置图标。
- **克隆流程**：两个 72dp 大圆钮（实心录音 Mic、tonal 导入）与下划线字段；有参考音频时显示 52dp 播放圆钮、可点按定位的 `PreviewWaveform` 与 7 根能量胶囊 `QualityMeter`（削波用 `c.danger`），保留 0.5–30 s 时长校验与「保存音色」胶囊。
- **模型与下载**：硬件摘要、模型安装状态（`✓` 与「校验」胶囊右对齐，隐藏冗长 sha256 列表）、分卷/续传/SHA-256 下载面板与下载源列表（已去 hairline 与多余「当前」文字）。
- **历史记录**：去方框高亮改 26dp 圆角 tonal 行、圆形播放钮、右上垃圾桶清空图标钮、详情圆角弹窗。
- **设置与高级参数**：去 hairline 分段列表与胶囊分段器；版本行连点 7 个小圆点依次点亮解锁高级参数；17 项参数主页只保留控件，点 `ⓘ` 弹出 17 种动效可视化图形 + 3 行事实行的无段落说明弹窗，支持恢复单项默认、恢复全部默认、导入/导出 JSON（schema v2，兼容 v1）。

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

### 3.4 性能优化：推理引擎与应用启动（本轮）

目标：在**不改变模型采样/解码数学逻辑与输出**（逐 token / 逐样本等价）的前提下，优化引擎加载、首次合成、流式合成与冷启动。

**引擎侧（`engine/`）**
- **会话并行初始化 + 解码器懒加载**：slow / fast / decoder 三个 `OrtSession` 并发创建；引擎就绪（`loadMs`）只等待生成必需的 slow+fast，decoder 在后台线程继续加载并与 prefill/生成重叠（首次真正解码前 `awaitDecoder()`）；构造失败 / `close()` 时由 watcher 线程回收迟到的 decoder 会话，避免泄漏或重复关闭。
- **图优化结果持久化**：`openOrtSession(optimizedCache=true)`（slow/fast 启用，decoder 不启用）把 ORT 全图优化后的模型写到模型目录旁的 `<model>.<sig>.opt.onnx`，`<sig>` 由 ORT 版本、后端、优化级别与源模型/`.data` 的大小与 mtime 计算；下次冷启动直接加载优化图，跳过耗时数秒的图优化；缓存损坏会自动删除并回退到源模型重建。0.1B slow 缓存 8.1 MB、fast 0.38 MB；0.6B slow 28.9 MB、fast 1.7 MB。
- **前缀状态持久化（0.1B 与 0.6B）**：与目标文本无关的参考音色前缀（参考文本 + 参考 codec codes 帧 + 模板 token）对应的 KV / Mamba 状态（0.1B 55.4 MB，0.6B 25.2 MB）持久化到 `files/audio8/engine-cache/prefix/prefix_<model>_<sha256>.bin`（magic/版本/position/各缓冲大小/CRC32 校验，临时文件原子改名；LRU 上限：0.1B 2 份、0.6B 4 份，单模型 ≤ 160 MB）。重启后首次合成直接命中磁盘前缀，只对目标文本后缀做 prefill。0.6B 新增 `prepare06Prefix` + `prefill06Range`：支持从任意 `input_pos` 携带已填 KV cache 续算，输出与原「整段 prefill」逐字节一致（见下 golden 哈希）。
- **编译分词器缓存**：5.8 MB 的 `tokenizer.json`（约 15 万条 merges）首次解析后，将合并表、merged id、字符表、added-token 前缀树写入 `engine-cache/tokenizer.<tag>.bin`（按 tokenizer 文件大小+mtime 命名，失效自动重建）。
- **流式解码流水线**：流式模式下每个 chunk 窗口交给独立解码线程（单线程 FIFO、按提交顺序回调），生成线程继续跑 slow/fast；取消 / 异常时置中止标志、停止派发并等待在途窗口结束（避免 decoder 会话在关闭后仍被使用）。输出 chunk 内容、顺序、最终音频与非流式等价结果与同步路径完全一致。
- **热路径微优化**：`RealBuf.zero` 用 64 KB 块批量拷贝替代逐元素写；`copySegmentsFromTensor` 由逐元素 JNI get/put 改为 direct buffer 整段 `put`；各 ctx 预计算输出名（`key_delta_i` 等）并复用 true/false 两份 feed map；`Result` 取值去掉每步 lambda 分配；`TtsSampling.sample` 只在 nucleus 前缀上计算 softmax 与 score（仍对全部候选各消耗一次 RNG，数值与原实现逐位一致）。
- **前缀预热接口**：`Audio8TtsEngine.warmPrefix(voice)` 在引擎就绪后由控制器提交到推理线程，计算当前音色前缀并落盘；若用户已发起合成则跳过，避免与首次合成争抢。

**启动侧（`app/`）**
- `Audio8Application.onCreate` 只负责构造 controller 并投递 IO 协程；`ModelCatalog` 解析改为 controller 内惰性（在 IO 线程首次访问时解析），SharedPreferences 首次读盘、历史/音色扫描、模型文件检查、更新自检全部移出主线程并并行执行。
- 新增 `Audio8UiState.booting`：首帧只绘制主题背景，后台一次性恢复并发布完整状态（主题/隐私/设置/音色/历史/模型状态），无空列表闪烁；恢复通常在第一帧渲染前完成，用户不会看到中间态。
- 安装状态（0.1B/0.6B 是否安装）缓存到 SharedPreferences（下载完成、手动校验、启动检查时维护），首帧不再逐个 stat 模型文件；后台真实磁盘检查会纠正陈旧标记。
- 启动时对 1–2 GB 模型文件的 SHA-256 全量复核改为延迟 12 s 且避开合成/引擎加载（`scheduleBackgroundVerify`），不再与首帧、会话初始化、首次合成争抢闪存与 CPU。
- `refreshStorageUsage` 合并并发目录扫描；`UpdateManager.onAppStarted` 把目录清理与待安装 APK 校验放到 `Dispatchers.IO`。
- Release 开启 R8（`isMinifyEnabled = true` + `isShrinkResources = true`，保留 `ai.onnxruntime.**` 与 `com.audio8.tts.engine.**`）：`classes.dex` 32.3 MB → 2.99 MB，APK 73.86 MB → 63.84 MB。

**实测数据 1：引擎（同一台 Windows 桌面机 JVM，真实权重，4 threads；`EnginePerformanceBenchmarkTest`，`AUDIO8_BENCH=true`，独立冷 JVM 进程）**

| 指标 | 优化前（v1.2.1 基线，冷 JVM） | 优化后（本轮，冷 JVM + 热缓存目录） | 提升 |
|---|---|---|---|
| 0.1B 引擎加载 `loadMs`（含 tokenizer/manifest/会话） | 13,776 ms | 1,036–1,083 ms | **12.7–13.3×** |
| 0.6B 引擎加载 `loadMs` | 10,310 ms | 1,871–1,962 ms | **5.3–5.5×** |
| 等价对照：原始会话顺序创建（无缓存）+ tokenizer JSON | 0.1B 4,506–5,280 ms / 0.6B 4,118–4,827 ms | 0.1B 1,036–1,083 ms / 0.6B 1,871–1,962 ms（并行+图缓存+懒 decoder+分词器缓存） | 0.1B 4.2–5.1× / 0.6B 2.1–2.6× |
| 分词器加载（`tokenizer.json` → 编译缓存） | 0.1B 521 ms / 0.6B 274–335 ms | 0.1B 26–38 ms / 0.6B 20–45 ms | **13.7× / 8–17×** |
| 0.1B 首次合成（新进程、无前缀缓存，冷 JVM） | prefill 9,367 / gen 984 / decode 581 / 总计 10,959 ms | prefill 4,347 / gen 464 / decode 376 / 总计 5,204 ms | 2.1×（prefill 2.15×） |
| 0.1B 新进程首次合成（前缀磁盘命中，正常 App 流程） | 同上 10,959 ms | prefill 300–342 / gen 460–469 / decode 376–378 / 总计 1,120–1,204 ms | **9.1–9.8×**（prefill 27–31×） |
| 0.6B 首次合成（同进程新前缀，冷 JVM） | prefill 521 / gen 659 / decode 494 / 总计 1,695 ms | prefill 329 / gen 406 / decode 328 / 总计 1,079 ms | 1.6× |
| 0.6B 新进程首次合成（前缀磁盘命中） | 1,695 ms | prefill 62–79 / gen 395–406 / decode 328–386 / 总计 720–865 ms | **2.0–2.4×** |
| 0.1B 流式 8 帧 chunk=4（引擎已热） | 2,340–2,503 ms | 1,350–1,477 ms（gen 413 被 decode 887–1008 覆盖） | 1.6–1.8× |
| 0.6B 流式 8 帧 chunk=4（引擎已热） | 2,078 ms | 1,152–1,241 ms（gen 385 被 decode 941–1,038 覆盖） | 1.7–1.8× |
| 0.6B 非流式换文本（前缀命中） | 1,451 ms | 549–600 ms | 2.4–2.6× |

**输出等价性（优化前后 codes 与 audio 的 SHA-256 前 16 位逐项一致）**：0.1B A 非流式 `480303101fd7f06c / 603e660530eeb5e2`、B 非流式 `b79720b40e525fec / 1971fc27021c4c4d`、A 流式 `21e6aafef36a2ef5`；0.6B A 非流式 `0ec2e1692b11fe20 / fd45d093fd1e9e2a`、B 非流式 `423fdda255a41d5d / c4e4d1ddd0adc1ef`、A 流式 `8e3df880d1af8ed2`。单测新增 `TtsSamplingEquivalenceTest`（300 组随机分布 × 两种采样风格，与旧实现逐位一致）；`OnnxEngineRealModelTest`、`TokenizerParityTest` 全部通过。

**实测数据 2：应用启动（x86_64 Android 14 软件模拟器，同一轮交替安装基线包 / 优化包，各 4 次冷启动）**

| 指标 | v1.2.1 基线包 | 本轮优化包 | 提升 |
|---|---|---|---|
| `Audio8Application ready`（主线程完成初始化日志） | 100 / 124 / 133 / 175 ms（中位 128.5 ms） | 11 / 18 / 22 / 27 ms（中位 20 ms） | **6.4×（+540%）** |
| `Audio8Bootstrap`（后台恢复，全部在 IO 线程） | 同步阻塞主线程（含在上项内） | 63 / 69 / 98 / 118 ms（中位 83.5 ms） | — |
| `am start -W TotalTime`（进程启动 → 首帧，含软件渲染的 Compose 首帧） | 1,941 / 2,014 / 2,116 / 2,274 ms（中位 2,065 ms） | 1,271 / 1,284 / 1,287 / 1,304 ms（中位 1,285.5 ms） | 1.61× |
| 0.6B 引擎就绪（模拟器，缓存热态） | 无缓存，每轮走完整图优化（新包首轮建缓存对照 19.4 s） | 5.8–9.0 s（日志：`Engine 0.6B ready`） | 约 2–3×（JVM 顺序初始化 4.18–4.49 s → 1.92–1.96 s 的同源对照） |
| APK / `classes.dex` 大小 | 73.86 MB / 32.3 MB | 63.84 MB / 2.99 MB | −13.6% / −90.7% |

正式发布产物（v1.2.3）：`dist/Audio8-TTS-1.2.3-release-debugsigned.apk`（63,836,486 字节，SHA-256 `28b38807ebb6ad9473ec5241a862267517b8617dcb52fd1b76373252138f7340`，debug 签名，R8）。模拟器实测：覆盖安装、冷启动与 0.6B 引擎加载、克隆页内置录音完整流程（撤销权限→系统权限对话框→允许→录制→停止生成参考音频）、设置页浅色/深色渲染均正常；JVM 真实权重单测 4 项、分词器 8 项、全量 245 项单测通过。1.2.2 的引擎/启动性能与缓存实测（v1.2.2 产物 `4f2cbb89…`）保持有效，本轮未改动引擎与启动路径。

**缓存位置与体量说明**：`files/audio8/engine-cache/{tokenizer.*.bin, prefix/*.bin}`（约 2.5 MB + 每音色 55 MB/25 MB，LRU 上限分别为 2/4 份）；模型目录内 `<model>.<sig>.opt.onnx`（0.1B 约 8.5 MB、0.6B 约 30.6 MB）。均为可丢弃缓存：删除后下次启动自动重建，不参与模型 SHA-256 校验；卸载或清除应用数据即全部清除。


## 4. 高级面板（17 项参数）

入口：设置页「高级参数」行，或连点「版本」行 7 次（未解锁时依次点亮 7 个小圆点，解锁后直接打开高级参数）。主页只显示名称、`ⓘ` 小圆钮与胶囊/滑块控件；点 `ⓘ` 弹出圆角动效面板：顶部为该参数的实时动效图形（17 种 `ParamVisualizer`），下方为范围、默认值、生效方式三行事实行与「恢复此项默认」按钮，不展示长段解释文字。右上角「更多操作」菜单支持恢复全部默认、导出 JSON、导入 JSON（严格校验，越界或未知字段拒绝并给出错误）、重载引擎。写入持久化（`advanced_settings_json`）。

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

- 仅声明 4 个权限：`INTERNET`、`ACCESS_NETWORK_STATE`（仅用于模型与更新检查/下载与仅 Wi-Fi 策略）、`RECORD_AUDIO`（仅克隆录音时运行时申请）、`REQUEST_INSTALL_PACKAGES`（仅用于安装内置更新模块下载并通过 SHA-256 校验的应用自身 APK，不用于安装其他来源）。文件导入/导出使用系统文档选择器（SAF），分享与更新安装包通过 `FileProvider`（`cache/audio8-share/`、`files/audio8/update/`），无需存储权限。
- 合成、克隆编码、播放、历史、音色库全部在本机完成；没有分析 SDK、没有遥测、没有上传代码路径。首次使用前显示隐私门，需点「同意并开始使用」。
- 参考音频与音色（`files/audio8/voices/<id>/codes.bin`、`reference.wav`、`meta.json`）、合成 WAV（`files/audio8/output/`）、历史（`history.json`）只存应用私有目录；卸载即清除。设置页显示占用并可清理历史音频。

### 7.1 应用更新（移植自 PaperLens 的更新模块）

`core/.../update/` 提供纯 Kotlin 核心（版本比较、GitHub Release 清单解析、带 Range 续传的 APK 下载与 SHA-256 校验、待安装元数据与启动自检），`app/.../update/UpdateManager.kt` 复刻 PaperLens 的状态机与策略，`app/.../ui/update/` 是黑白极简风格的三块界面（设置页「应用更新」区、更新卡片、底部更新面板）。

- **状态机**（与 PaperLens 一致）：`idle → checking → available → downloading → ready → error`；`ready` 后交给系统安装器完成覆盖安装。
- **更新通道**：GitHub Releases 最新发布 `https://api.github.com/repos/HanQingHub/Audio8-TTS/releases/latest`，取 `tag_name`、`body`（更新日志，按轻量 Markdown 渲染）、APK 资产与 `digest`（`sha256:`）；远端版本不大于 `Audio8AppInfo.VERSION_NAME` 即判定「已是最新」。
- **更新策略**（设备级持久化 `update_policy`）：`询问`（默认，发现新版本弹出更新面板）/ `自动`（发现后后台下载，完成后弹出面板）/ `关闭`（启动不自动检查，仍可手动检查）；启动 3 s 后按策略自动检查一次，手动检查失败会在全局提示条给出原因。
- **下载与校验**：APK 落在 `files/audio8/update/<asset>.apk`，先写 `.part`；中断/取消保留分片、重试时用 HTTP `Range` 续传（服务端忽略 Range 时自动归零重下）；完成后校验文件大小与 SHA-256，再原子改名；取消会立即关闭活动连接，分片随即清理；进度按 200 ms 窗口平滑计算速度与剩余时间。
- **安装**：`ready` 时若未授予「安装未知应用」权限，按钮显示「去允许安装」并跳转系统 `ACTION_MANAGE_UNKNOWN_APP_SOURCES` 页面，返回后通过 `host` 回调自动刷新为「安装更新」；点击后经 `FileProvider`（`fileprovider` / `audio8-update`）调起系统 `PackageInstaller`，由用户确认覆盖安装（Android 不允许静默安装）。模型、音色、历史都在应用私有目录，覆盖安装不受影响。
- **启动自检**（PaperLens `startup_check` 的 Android 对应物）：下载完成即写入 `update/pending.json`；下次启动时若当前版本已不低于待安装版本，清理缓存；若缓存 APK 仍完整且版本更高，直接恢复「更新就绪」卡片；若缓存损坏则清除并提示重新检查。
- **界面**：设置页「应用更新」区包含一行「当前版本（16sp Medium）+ 版本值（14sp）+ `检查更新` 按钮」、状态点与状态文案、上次检查时间（12sp）、`更新策略` 分段控件与策略说明，以及随状态展开的更新卡片（`v当前 → v目标`、下载进度条/速度/剩余时间、校验结果、`更新详情/立即更新/查看进度/取消下载/安装更新/重试下载`）；底部更新面板展示版本对照、安装包大小、发布时间、SHA-256 摘要、可滚动的 Markdown 更新日志、进度块与随阶段变化的操作按钮。
- **实测（emulator-5554，Android 14 x86_64）**：debug 构建检查真实 GitHub API 得到「已是最新版本」（v1.1.0）；临时以 `1.0.0` 构建验证「发现新版本 v1.1.0」→ 更新面板与日志渲染 → `立即更新` 下载进度（实测 19 KB/s 网络下进度、速度、剩余时间持续刷新，模拟器到 GitHub CDN 很慢）→ `取消下载` 立即回到 available 并清空 `.part`；写入模拟的 `pending.json` 后冷启动进入「更新就绪」并显示大小校验，点击「去允许安装」跳到系统授权页，授权返回后按钮自动变为「安装更新」，点击成功调起 `com.android.packageinstaller`。验证用临时降版本改动已还原为 `1.1.0 (2)`。

## 8. 验收与未验证边界

### 8.1 构建与测试（1.2.3 最终源码，全部通过）

| 项目 | 结果 |
|---|---|
| `:engine:test :core:test :app:testDebugUnitTest` | **247 tests，0 failures，0 errors，2 skipped**（分模块：engine 18 / core 177 / app 52；245 项通过；跳过项为依赖本机特定条件的 `NumpyNpyTest` 1 项与手动基准 `EnginePerformanceBenchmarkTest` 1 项） |
| `:app:assembleRelease` | BUILD SUCCESSFUL（`app/build/outputs/apk/release/app-release.apk`，versionCode=6 / versionName=1.2.3；已复制到 `dist/Audio8-TTS-1.2.3-release-debugsigned.apk`，63,836,486 字节，SHA-256 `28b38807ebb6ad9473ec5241a862267517b8617dcb52fd1b76373252138f7340`） |
| v1.2.3 发布包模拟器验收 | 覆盖安装后冷启动正常；设置页浅/深色字号统一实拍（`screenshots/v1.2.3/`）；撤销 `RECORD_AUDIO` → 录音弹出系统权限对话框 → 允许 → 12.4 s 录音生成草稿参考音频（「近乎无声」判读，模拟器无麦克风输入）；`RECORD_AUDIO` 已在 release manifest 中（`aapt dump permissions`） |
| v1.2.2 发布包模拟器验收（历史） | 覆盖安装后冷启动、0.6B 引擎加载（5.8–9.0 s）、25.2 MB 前缀缓存/2.5 MB 分词器缓存/30.6 MB 优化图缓存落盘、UI 渲染正常，`Audio8Application ready` 中位 20 ms（v1.2.1 中位 128.5 ms） |
| `adb install -r dist/Audio8-TTS-1.2.1-release-debugsigned.apk`（v1.2.0 覆盖包）→ 应用内自动更新 | Success（模拟器 emulator-5554：先装 v1.2.0 (3) 覆盖包，v1.2.1 发布后应用内检查更新 → 下载 → SHA-256 校验 → 系统安装器升级到 versionCode=4 / versionName=1.2.1，见 8.3） |
| release 包实机 UI 走查与截图 | 全部页面冷启动与切页正常：深色/浅色合成完成态、播放中扫亮与 seek 定位、声音面板、音色库、历史、模型管理、存储、高级参数与动效弹窗（`screenshots/v1.2/` 12 张实拍图） |
| 首尾空格合成文本回归验证 | 输入以空格结尾的文本合成完成后，中央大圆钮正确保持「播放」态（修复 `trim` 比较导致的按钮错态）；修改文本后右侧「重新合成」圆钮出现小圆点提示 |

测试类明细（1.2.3：`:engine:test :core:test :app:testDebugUnitTest` 共 247 项、245 通过、2 跳过、0 失败；由当前 `test-results` XML 直接统计）：NumpyNpyTest 4（1 skipped）、OnnxEngineRealModelTest 4、TokenizerParityTest 8、TtsSamplingEquivalenceTest 1、EnginePerformanceBenchmarkTest 1（手动基准，默认 skipped）、AudioEffectsTest 9、ReferenceAudioTest 7、ResamplerTest 9、TonePresetTest 9、VoiceStoreTest 14、WavCodecTest 18、ModelDownloadManagerTest 47、HardwareRecommendationTest 20、HardwareSnapshotAndBenchmarkTest 7、PendingUpdateStoreTest 2、UpdateCheckerTest 5、UpdateDownloaderTest 12、UpdateReleaseParserTest 7、UpdateStartupTest 4、UpdateVersionTest 7、AudioPipelineScenarioTest 13、PlaybackPolicyTest 3、AppSettingsCodecTest 32、ToneCurveResponseTest 4。
其中 1.2.0 新增 `PlaybackPolicyTest`（`streamTrackRate` 恒 44100、`streamDurationMs` 计算、`seekWindow` 切片起点/总长/非有限值与越界钳制且不修改原数组）与 `ToneCurveResponseTest`（`TonePreset.NATURAL` 全频段 ≈0 dB，`WARM`/`DEEP` 低频增益高于高频，`BRIGHT`/`CLEAR` 高频增益高于次低频，16k/24k/44.1k/48k 四种采样率下频响曲线有限且在 ±30 dB 内）。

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

### 8.3 应用内自动更新端到端验证（v1.2.0 → v1.2.1，真实 GitHub 通道）

在模拟器 `emulator-5554`（Android 14 x86_64）上以已安装的 v1.2.0（versionCode 3）为起点，全程不借助 adb 安装，验证正式发布后的更新链路：

| 步骤 | 实测结果 |
|---|---|
| 发布通道 | GitHub `releases/latest` 返回 `tag_name=v1.2.1`、APK 资产 `Audio8-TTS-1.2.1-release-debugsigned.apk`（73,860,417 字节，`digest=sha256:56a077bc8184f0cfff8900bf7bfde008488815a228cd593b5e26ee0b4b560618`） |
| 启动自动检查（策略=询问，延迟 3 s） | 冷启动后自动弹出「应用更新：发现新版本 v1.2.1 / 当前 v1.2.0 / 安装包大小 70.44 MB / 发布时间 / 完整性校验 SHA-256 · 56a077bc… / 更新日志（轻量 Markdown 渲染）」（`screenshots/v1.2.1/07_update_available.png`） |
| 下载 | 点「立即更新」→ 进度刷新为 16.0% · 11.30 MB / 70.44 MB · 3.56 MB/s · 剩余 16 秒（`08_update_downloading.png`） |
| 校验与就绪 | 下载完成经大小 + SHA-256 校验 → 「更新就绪 / 安装包已就绪 · 70.44 MB · SHA-256 已校验」（`09_update_ready.png`） |
| 安装未知应用权限 | 点「去允许安装」跳到系统「Install unknown apps › 声息 Audio8」→ 打开「Allow from this source」（`adb shell appops get com.audio8.tts REQUEST_INSTALL_PACKAGES` → `allow`）→ 返回应用后按钮自动从「去允许安装」变为「安装更新」 |
| 系统安装器 | 点「安装更新」调起 `com.google.android.packageinstaller/.PackageInstallerActivity`，显示「Do you want to update this app?」→ 点 Update → `dumpsys package com.audio8.tts` 变为 `versionCode=4 / versionName=1.2.1`，系统提示「App installed.」（`10_system_installer.png`、`11_installed.png`） |
| 升级后自检 | 从安装完成页点 Open 进入 v1.2.1：原有 0.6B 模型、克隆音色「模拟器克隆测试」、语速 1.10× 均保留；启动自检未再弹出更新面板（pending 已清理） |
| 已是最新 | 设置页显示「当前版本 v1.2.1 · 已是最新版本」；手动点「检查更新」后 `上次检查` 时间刷新，仍为「已是最新版本」（`04_settings_update_light.png`） |

### 8.4 已实现并验证的路径 vs 未在真机端到端验证的部分

| 功能 | 状态 |
|---|---|
| 0.1B 真实推理：非流式/流式/取消/音频后处理/历史/WAV 导出 | 模拟器实测通过（当时 0.1B 仍随 APK 内置）；引擎 JVM 单测通过 |
| 0.1B 改为在线下载（清单/Bundle 下载状态机/移除 APK 资产/默认音色从下载目录读取） | 清单 `bundled=false`、APK 不含 `assets/models`（73.7 MB）、169 项单测通过、release 构建通过；**未在模拟器/真机完整下载 0.86 GB 的 0.1B 包，也未查看新下载 UI 页面** |
| 0.6B 真实推理：流式合成 / 克隆编码 | 模拟器端到端通过：ModelScope 全量下载→校验→切换加载→克隆编码→克隆音色流式合成 3.111 s（见 8.2）；0.6B 非流式在模拟器未单独点测（JVM 真实权重单测覆盖） |
| 下载器：分卷/续传/Range/多源回退/仅 Wi-Fi/空间检查/SHA-256 | 47 项 JVM 单元测试通过；三个真实源逐文件探测通过；**模拟器实测 ModelScope 全量下载 + 暂停续传 + 逐文件 SHA-256 通过**；备用源自动切换仅在 JVM 测试验证（模拟器未人为打断主源） |
| 克隆页：导入/试听/编码/保存 | 模拟器实测：SAF 选文件导入 `ref_zh.wav`、ADBKeyboard 注入原文与音色名、0.6B 编码保存成功并出现在合成台音色选择器；**删除音色、录音回放听感未逐项点测**；控制器与 VoiceStore 14 项单测通过 |
| 1.2.3 内置录音权限与空录音修复 | 模拟器实测：撤销 `RECORD_AUDIO` 后点录音弹出系统权限对话框；允许后进入录音态并计时；停止后生成草稿参考音频并显示判读。release APK 的 `uses-permission RECORD_AUDIO` 已用 `aapt dump permissions` 核对。**真机麦克风实测缺失**：本轮仍无可用真机，失效音源回退（`UNPROCESSED` 只回数字静音 → 换 `MIC` 等）只在代码路径与模拟器（全部音源皆静音，探测 3 次后落到 `DEFAULT` 并保持采集）验证，真机听感与具体机型的音源行为需真机复核 |
| 试听/流式播放与录音 | 模拟器以 `-no-audio` 启动，`AudioTrack` 立即消耗完全部缓冲；1.1.0 实测试听整段 1.207 s 音频时 `AudioTrack` 收到全部 53,248 帧（修复前因 PCM16 符号 bug 负半波变为满幅尖峰，是「杂音爆音听不了」的主因）；**真实麦克风录音（音源探测/回退、采样率回退、峰值/削波统计）与扬声器/耳机真实听感仍未在真机验证**，需要真机复核 |
| 1.1.0 录音/导入清洗与判读 | 模拟器实测：导入削波参考（24 kHz、54.43% 削波）→ 判读「检测到削波 / 建议重录」→ 保存后参考被清洗为 44.1 kHz / −3 dBFS / 零削波 / 零直流，编码后显示「音质良好」；真实麦克风录音路径的清洗由同一 `ReferenceAudio.clean` 完成，JVM 场景测试覆盖 6 种采样率与过载/低电平/静音/长录音 |
| 1.1.0 音色风格 | core 单测覆盖 5 档 × 4 种采样率频响与流式分块一致性；模拟器实测「温暖」合成与试听（结果 1.207 s / 峰值 0.8414 / 重心 697 Hz / >4 kHz 能量 0.00%），UI 胶囊、曲线、摘要与音色库横条截图见 `screenshots/v1.1/` |
| NNAPI 后端 | 代码路径存在并在设备探测为可用时开放；**未在支持 NNAPI 的真机验证**，默认关闭 |
| 硬件推荐/基准/降级 | 推荐与硬件单测通过；0.1B 加载失败降级的代码路径在开发过程中曾实际触发并修复（API 兼容性与正则问题）；**0.6B 加载失败自动降级 0.1B 的端到端场景未在真机触发验证** |
| 深色/浅色模式、无障碍 | 深色与浅色截图已分别在 1.2.0 / 1.2.1 release 包实拍（`screenshots/v1.2/`、`screenshots/v1.2.1/`）；图标与图形按钮均带中文 `contentDescription` 语义标签；未做 TalkBack 逐屏实机走查 |
| 应用内自动更新（检查→下载→校验→安装） | v1.2.1 release 包在模拟器上以真实 GitHub 通道端到端实测通过（v1.2.0 → v1.2.1 升级成功，见 8.3）；「自动」策略与「取消下载」即时中断在 1.1.0 验证，本轮未重复点测 |
| 0.6B 包 SHA-256 | 模拟器经 ModelScope 全量下载后，下载器逐文件校验大小与 SHA-256 全部通过（清单 1,015,299,481 字节） |

### 8.5 本轮性能优化的验证边界

- 引擎数据来自桌面 JVM 真实权重基准（`EnginePerformanceBenchmarkTest`，无模拟器并发负载）与单测；未在 arm64 真机上测量绝对耗时，真机数字会因内存带宽 / 大小核调度而不同，但优化机制（并行初始化、图缓存、前缀缓存、分词器缓存、流式流水线、批量缓冲拷贝）与平台无关。
- 模拟器 A/B 数据为同一台软件模拟器上交替 `adb install -r` 的 4 轮冷启动中位数；`TotalTime` 中系统进程启动与软件渲染 Compose 首帧占主要部分，不可线性外推到真机；`Audio8Application ready` 反映的是应用自身主线程初始化开销。
- 引擎/分词器/前缀缓存均为可重建缓存文件，不改变官方模型包内容与 SHA-256；首次安装后首轮仍会生成优化图缓存（0.6B 模拟器约 19 s），之后每轮冷启动走缓存热路径。v1.2.3 已发布 GitHub Release `v1.2.3`（APK 资产 `Audio8-TTS-1.2.3-release-debugsigned.apk`）；1.2.3 的自动更新链路未重复端到端点测（版本比较/解析逻辑未改动，1.2.0 → 1.2.1 的实测见 8.3）。1.2.2 与之前的性能实测仍对应 v1.2.2 产物（`4f2cbb89…`）。
- **内置录音仍缺真机验证**：1.2.3 的权限核对与“失效音源只回数字静音时自动换源”是为真机报告的空录音问题而加，模拟器没有可用麦克风输入（所有音源都是数字静音），只能验证权限对话框、录音态、停止落盘与探测不崩溃；`UNPROCESSED` 在具体机型上是否回静音、换到 `MIC` 后能否采到语音，需要真机确认。
- R8 混淆/裁剪后的 release 包已在模拟器验证 UI 渲染、历史/音色反序列化、引擎加载与前缀落盘；未在真机验证自动更新下载/安装等低频路径（逻辑与规则未改动）。
- 原始模型采样/解码数学与官方流式窗口语义未改动；优化前后 golden 哈希一致。`0.1B` 在默认音色下首次启动会在后台预热前缀（约 1 次前缀 prefill 的计算量），后续进程直接命中磁盘缓存。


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

### 9.2 v1.2.0 截图（release 包，模拟器，`screenshots/v1.2/`）

| | |
|---|---|
| `01_studio_result_dark.png` 深色合成完成态：三圆钮 Dock（中央播放）、右上 Share/More、开放编辑器与纯数字字数 | `02_studio_playing_dark.png` 播放中：圆角停止键、进度圆弧、白色扫亮波形与圆点播放头光晕 |
| `03_sound_sheet_dark.png` 声音面板：5 音色胶囊 + 频响曲线珠点 + 语速胶囊预览 + 音高正弦波 + 语言胶囊 | `05_storage_dark.png` 存储空间：4 段灰阶圆头比例条、图例圆点与完整圆环 Info 图标 |
| `06_advanced_dark.png` 高级参数主页：胶囊分段器、圆钮滑块与语速动效小胶囊，无大框套细字 | `07_param_backend_anim.png` 推理后端动效面板：节点网络动效 + 单行 NNAPI 状态胶囊 + 三行事实行 |
| `08_studio_result_light.png` 浅色合成结果态：黑白反相层次与胶囊底栏 | `09_param_info_dialog.png` 量化档位动效弹窗：宽台阶阶梯曲线 + 范围/默认值/生效方式 |
| `10_history_dark.png` 历史页：圆形播放钮与 26dp 圆角行、垃圾桶图标钮 | `11_voices_dark.png` 音色库：5 音色药丸、选中 tonal 圆角行、禁用试听圆为柔和灰底 |
| `12_settings_dark.png` 设置页下半部：v1.2.0 版本卡片、更新策略胶囊与许可事实行 | |

### 9.3 v1.2.1 截图（release 包，模拟器，`screenshots/v1.2.1/`）

| | |
|---|---|
| `01_studio_light.png` 合成台（浅色）：统一 6 档字号与胶囊底栏 | `02_voices_light.png` 音色库：5 音色胶囊、72dp 圆角 28 行、40dp 试听圆 |
| `04_settings_update_light.png` 设置页：外观/更新策略标签在上 + 全宽分段器、v1.2.1 已是最新 | `05_advanced_light.png` 高级参数：16sp 标签 + 36dp 信息按钮 + 44dp 分段控件 |
| `06_advanced_lower_light.png` 高级参数下半部：采样率/语速/音高动效预览 | `03_history_light.png` 历史页：72dp 圆角行与统一播放钮 |
| `07_update_available.png` 应用内更新：发现新版本 v1.2.1 与更新日志 | `08_update_downloading.png` 下载中：进度 / 速率 / 剩余时间 |
| `09_update_ready.png` 更新就绪：安装包已就绪 · SHA-256 已校验 | `10_system_installer.png` 系统安装器确认更新；`11_installed.png` 系统提示 App installed |

### 9.4 v1.2.3 截图（release 包，模拟器，`screenshots/v1.2.3/`）

| | |
|---|---|
| `01_settings_light.png` 设置页（浅色）：行标签 16sp、行值 14sp、分段控件 16sp，「当前版本 v1.2.3」单行完成 | `02_settings_lower_light.png` 设置页下半部：「版本」「0.1B/0.6B 许可」行与其余设置行同字号阶梯 |
| `03_settings_dark.png` 设置页（深色）：同一字号阶梯在深色主题下的实际效果 | |

## 10. 目录结构与复现实验

```
app/                    Android 应用模块（源码、资源；不内置模型权重，0.1B 与 0.6B 均在线下载）
  update/UpdateManager.kt          应用更新状态机（移植自 PaperLens：检查→下载→就绪→安装）
  ui/update/                       设置页「应用更新」区、更新卡片、底部更新面板、Markdown 日志渲染
engine/                 推理引擎（纯 Kotlin/JVM，可独立测试）
core/                   下载、硬件、音频处理、音色存储、应用更新核心（update/：版本比较、清单解析、续传下载与校验）
dist/                   最终 release APK
docs/                   模拟器真实合成样例 WAV
screenshots/            关键页面截图（模拟器实拍；`mono/` 为黑白主题过程截图，`v1.1/` 为 1.1.0 截图，`v1.2/` 为 1.2.0 极简胶囊版实拍截图，`v1.2.1/` 为 1.2.1 排版与尺寸统一版实拍截图，`v1.2.3/` 为 1.2.3 设置页字号统一实拍截图）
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
