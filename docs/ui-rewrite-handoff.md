# 声息 Audio8 · 前端重写任务交接提示词

> 直接把这整份文件当提示词交给下一个 Agent。当前任务处于「UI 全部写完并编译通过、已在模拟器跑通大半页面、克隆保存闭环被内核 LMK 中断、一批细节待修」的状态。

---

## 一、任务目标

把原生 Android 应用「声息 Audio8」（Kotlin + Jetpack Compose，BOM 2024.12.01，Material3，单 Activity，包名 `com.audio8.tts`，项目根 `D:\github\3`）的 UI 按**已定稿硬约束规约 `D:\github\3\docs\ui-spec.md`** 整体重写为纯黑白 + 灰阶、昼夜双主题、物理弹簧动效、真实声波舞台、零解释性小作文的「精密乐器」气质界面，并 100% 保留原有业务能力。

用户已对 6 项拍板全部回复「**全按推荐**」，不可回退改向：

- 默认「跟随系统」主题；深色纯黑 `#000000`、浅色纯白 `#FFFFFF`。
- 底栏 **3 个纯文字 Tab**（合成 / 音色 / 历史）+ 滑动短横线指示器；设置图标放各主 Tab 右上角；克隆并入音色页；模型管理放模型选择 Sheet 与设置内。
- 唯一彩色例外：`danger` 红，仅错误文字/图标与删除确认，屏幕面积 <1%。
- 录音实时电平**要做**；播放进度拖动 seek **不做**。
- 语速 / 音高 / 标注语言 / 流式开关 4 项下放到合成页「声音调节」Sheet；高级面板 16 项全部保留。
- 克隆保存成功后**直接回合成页并自动选中新音色**。

契约：`Audio8Root(state: Audio8UiState, actions: Audio8Actions, modifier)` 纯函数，`MainActivity` 直接调用。`engine/`、`core/` 一行不动；`MainActivity.kt` 的权限/SAF/分享 launcher 不动；`AppSettingsCodec` 不动。

---

## 二、环境与命令硬性要求（违反会浪费大量轮次）

- 当前为**本地 Windows**，只能用 `PowerShell` 工具（Bash 禁用）。用户已开「完全访问」：**不要传 `sandbox_permissions: require_escalated`，不要向用户申请执行确认**。
- `D:\github\3` **不是 git 仓库**，没有回退能力。
- 每次调 Gradle 前必须重设环境：
  ```powershell
  $env:JAVA_HOME='D:\tool\android\jdk-17.0.20.1+1'; $env:ANDROID_HOME='D:\tool\android\sdk'; $env:ANDROID_SDK_ROOT='D:\tool\android\sdk'; $env:ANDROID_AVD_HOME='D:\tool\android\avd'
  $env:PATH="$env:JAVA_HOME\bin;D:\tool\android\sdk\platform-tools;D:\tool\android\sdk\emulator;$env:PATH"
  Set-Location -LiteralPath 'D:\github\3'; & .\gradlew.bat :app:assembleDebug --console=plain
  ```
- **多文件批量文本修改一律用 Python 3.13**（`$py = @' ... '@; $py | python -`，读写 `encoding="utf-8"`，行尾 LF），并先做精确匹配断言。
  **严禁**用 PowerShell 函数 + scriptblock 批量改文件：未赋值的函数调用会把返回值推进输出流，与末尾变量拼成「两份全文」，曾造成 684 条重复声明错误。单文件小改优先 `Edit`。
- 不要 `Get-Content` 整个 `app/src`（会读进数百 MB `.onnx` 卡死）；PowerShell 变量不要用 `$pid`（撞只读 `$PID`）。
- 截图**不要**用 `> file.png` 重定向 `adb exec-out screencap`（PowerShell 破坏二进制）。用现成脚本。
- 测试辅助脚本：`C:\Users\wuzhe\AppData\Local\DoubaoWork\User Data\Default\.doubaowork\agent_mode\workspace\.sessions\38462908812400386\agents\m_0cwrCplOweW\qa.py`
  用法：`sys.path.insert(0, r"<上面目录>"); import qa`。提供 `qa.adb(*args)` / `qa.nodes()`（文本 `_ui.xml` 落在 `D:\github\3\screenshots\mono\_ui.xml`）/ `qa.print_nodes()` / `qa.tap(label, contains=False)` / `qa.tap_xy(x,y)` / `qa.key_back()` / `qa.shot(name)` / `qa.night(bool)`。
  取 PID 用 `$appPid = (adb -s emulator-5554 shell pidof com.audio8.tts).Trim()`（可能为空，先判空）。

---

## 三、已完成（已落盘、编译通过、装机运行）

### 新 UI 代码（全部已写入）
```
ui/
  Audio8Root.kt            新根壳：MonoTheme / 隐私门 / 主壳 / 二级栈 / 高级覆盖 / MiniPlayer / BackHandler 优先级
  UiContract.kt            契约（仅 CloneState 增加 recordingLevel: Float = 0f）
  theme/      Color.kt Type.kt Dimens.kt Motion.kt Theme.kt
  components/ Icons.kt Primitives.kt Sheets.kt Feedback.kt Waveforms.kt MiniPlayer.kt
  studio/     StudioScreen.kt StudioSheets.kt（模型 / 音色 / 声音 / 结果详情 四个 Sheet）
  voices/     VoicesScreen.kt CloneScreen.kt
  models/     ModelManagerScreen.kt DownloadSourcesScreen.kt
  history/    HistoryScreen.kt HistoryDetailSheet.kt
  settings/   SettingsScreen.kt StorageScreen.kt AdvancedScreen.kt PrivacySheet.kt
```
旧 7 个 UI 文件已删除（`Audio8Theme/Components/HistorySettingsScreens/ModelsScreen/StudioScreen/VoicesCloneScreens/AdvancedPanel.kt`），`ui/` 顶层只剩 `Audio8Root.kt`、`UiContract.kt`、`UiFormat.kt`、`Audio8AppInfo.kt`。

底层最小扩展（已做）：`PcmRecorder.currentLevel` + 控制器录音 ticker 写 `CloneState.recordingLevel`（复用既有 100ms 计时器，不新增刷新频率）。

DayNight 启动主题已改为黑白纯色（`values/`+`values-night/` 的 `colors.xml`、`themes.xml`），实测深色冷启动不闪白。

### 构建与测试
- `:app:assembleDebug` **BUILD SUCCESSFUL**（0 错误，仅 `navigationBarColor`/`isStatusBarContrastEnforced` 废弃警告）。
- APK：`D:\github\3\app\build\outputs\apk\debug\app-debug.apk`，已 `adb install -r` 到 `emulator-5554`。
- `:app:testDebugUnitTest` 通过（exit 0）；`:engine:test`/`:core:test` 因未改动显示 UP-TO-DATE，**尚未 `--rerun` 强跑 164 个测试取全量证据**。

### 已实测通过（深色，截图在 `D:\github\3\screenshots\mono\`）
隐私门 + 隐私详情 Sheet、Studio 空态 / 输入 + 键盘态（底栏与主按钮紧贴键盘、零遮挡）/ 生成中扫描光带 + 取消 / 完成态真实 WAV 波形 + 试听·导出·分享 / 回放游标、模型 Sheet、音色 Sheet、声音 Sheet、历史列表、历史详情 Sheet、音色库、克隆空态、SAF 导入成功（3.3 s 真实波形 + 重录/重新导入）、克隆空字段点保存的就地红字校验。

隐私门、Studio、历史详情、克隆页的纯黑白质感已验证达标：无彩色、无卡片套卡片、无副标题小作文。

---

## 四、当前卡点（最重要，必须先解决）

### 根因：克隆保存音色时被内核 LMK 杀掉进程（不是 Java 崩溃）
日志实证：
```
lowmemorykiller: Kill 'com.audio8.tts' (4668), uid 10193, oom_score_adj 0 to free 531368kB rss, 1637732kB swap;
  reason: min watermark is breached and swap is low (6376kB < 190056kB)
```
`logcat -b crash` 与 `dumpsys dropbox` **均无** `com.audio8.tts` 记录 → 属内核低内存查杀，不是异常闪退。

内存账（已核对）：
- 模拟器 `MemTotal ≈ 2.53 GB`（`D:\tool\android\avd\avd34.avd\config.ini` 中 `hw.ramSize=1536M`，运行态约 2.4–2.5 GB），swap 约 1.9 GB zram，LMK 在 swap 剩余 <190 MB 时开杀；`nproc=4`。
- 常驻 0.1B TTS 引擎峰值内存 **1.35 GB**（历史详情里记录过）。
- 音色编码器资产 `app/src/main/assets/models/0.1B/registration/codec_encoder_fp16.onnx.data` = **395 MB（FP16）**，在 x86 CPU 上展开 FP32 + ORT arena 后约 **1 GB**。
- 两者同时在内存 ≈ 2.4 GB → 必然触发 LMK，连 GMS/桌面/输入法全部被扫，进程被杀后又被系统重启，进一步挤压。

代码缺陷（`app/src/main/java/com/audio8/tts/controller/Audio8Controller.kt` `saveVoiceFromDraft()`，约 1596–1667 行）：
- 用 `encodeExecutor` 加载 `encoder` 并**永久缓存**（`encoder` 字段），编码完成不释放。
- 而原作者已预留 `LoadReason.CLONE` 枚举（第 819 行）和 `closeEngineOnly()`（第 939 行），**从未接通**。

### 建议的最小修法（对真机同样有益，不改 engine/core）
1. 编码前 `closeEngineOnly()` 卸载常驻 TTS 引擎（模型文件状态仍为 READY，`isModelReady` 不受影响，`ensureEngineBlocking` 会按需重建）。
2. 编码器**即用即关**：编码完成后立即 `encoder.close(); encoder = null; encoderConfig = null`，不常驻缓存。
3. 编码用低线程数（1–2 线程）创建 session，明显缩小 ORT arena。
4. 保存成功后用 `LoadReason.CLONE` 调 `loadEngine(currentModel, ...)` 在后台把 TTS 引擎恢复，再回到合成页。
峰值从 ~2.4 GB 降到 ~1.1 GB。
5. 另可考虑把 AVD 内存加大后重启模拟器：`emulator -avd avd34 -memory 4096 -gpu auto -no-boot-anim -no-snapshot-save`（WHPX 硬件加速可用）。

### 附带踩坑（SAF）
Android 14 `DocumentsUI` 里点文件**网格卡片**会弹出系统内置播放器浮层且不返回 URI。必须切到 **List view**（`desc='List view'`）再点**文件名文本行**才正确返回。`MEDIA_SCANNER_SCAN_FILE` 广播无法让 `Recent` 收录文件，走 `Show roots → Downloads → List view`。

---

## 五、待修 UI 细节（已逐个定位，附精确方案）

1. **`MonoIcons.Settings` 画坏**（`components/Icons.kt` 第 50–64 行：两个同心圆 + 8 条辐射线，20 dp 下糊成一团破太阳）。
   → 改干净几何：三横滑块（`moveTo(4f,7f); lineTo(20f,7f)` 等三条线，y = 7/12/17，右侧各一个小圆点），或齿轮：一圆 + 6 条短齿（半径 6.3→9.4，角度 0/60/…/300），全部控制在 24×24 viewport 内。

2. **历史行元数据被省略号截断**（`history/HistoryScreen.kt` 约 164–176 行）。
   → 由 5 段 `MM-dd HH:mm · 音色 · 默认女声 · 4.9 s · 0.1B` 减为 3 段 `UiFormat.time(createdAt) · voiceName · UiFormat.durationSec(durationMs)`，字体由 `MonoType.monoSmall`（等宽字体把中文与间隔号撑开）改为 `MonoType.meta`。

3. **默认音色无参考音频时试听按钮仍高亮可点**（`voices/VoicesScreen.kt` 约 163–182 行、`studio/StudioSheets.kt` 约 328–350 行）。`VoiceProfile.audioPath` 对 0.1B 默认音色为 null（只有 `reference_codes.npy`）。
   → 加 `val canPreview = !voice.audioPath.isNullOrBlank()`；`monoPlainClickable(enabled = canPreview, onClickLabel = if (!canPreview) "无参考音频，不可试听" ...)`，禁用时圆圈边框与三角 `alpha = 0.3f`；元数据无音频时只显示 `默认`，不显示 `· 5.1 s`。
   （`monoPlainClickable` 已有 `enabled` 参数，见 `Primitives.kt:178`。）

4. **二级页 / 高级面板覆盖时底层主壳仍在无障碍树**（uiautomator dump 同时出现 Voices 顶栏底栏与 Clone 节点）。
   → `Audio8Root.kt` 的 `MainAppShell` 根 `Column` modifier 在 `secondaryStack.isNotEmpty() || advancedVisible` 时追加 `Modifier.clearAndSetSemantics {}`（`import androidx.compose.ui.semantics.clearAndSetSemantics`）；`AdvancedScreen` 覆盖层同理。

5. **克隆参考音频播放键在 UI dump 中无 onClickLabel/desc**（`voices/CloneScreen.kt` 约 254 行用了 `monoPlainClickable(onClickLabel = ...)`）。→ 核实是否需要在 `Box` 上加 `.semantics { contentDescription = ... }`，让读屏与自动测试能定位。

（可选小优化：`StudioScreen.soundSummary()` 已含 `流式` 标识，符合规约，无需改。）

---

## 六、尚未实测的功能清单（逐项在模拟器点通）

- **克隆端到端（被 LMK 中断处继续）**：编码进度 → 保存成功 → 自动回合成页并选中新音色 → 再进克隆页不残留旧草稿（`consumedAudioStamp` 机制）。
- 克隆音色在音色库行内试听 + `MonoMiniPlayer` 跨页播放 / 停止 / 点按回上下文。
- 音色行 `⋯` 菜单：默认音色只有「查看参考文本」无删除；克隆音色「删除」走 `danger` 确认 Dialog。
- 录音：`RECORD_AUDIO` 权限弹窗、拒绝后就地红字 + 重试 / 系统设置、授权后计时与 `RecordingWaveform` 实时电平、30 s 自动停、录音中返回键先 `onStopRecording()`。
- `ModelManagerScreen`：0.1B 状态、0.6B 下载按钮 / 进度细线 / 暂停 / 继续 / 校验 / 取消下载二次确认（**不要真的下满 1.015 GB，开始后即取消**）、`设备与基准` 折叠、`推荐依据`。
- `DownloadSourcesScreen`：源上移 / 下移（`animateItem()`）、恢复默认确认。
- `SettingsScreen`：三主题分段器（跟随系统 / 浅色 / 深色）、仅 Wi-Fi 开关、隐私说明 Sheet、版本号连点 7 次解锁（第 3–6 次显示「再点 N 次」，不弹大字报）、许可详情。
- `StorageScreen`：存储分类统计、清空历史音频确认文案与实际清理范围一致。
- `AdvancedScreen` 16 项：4 组展示、步进与点数值弹输入框（无浮点尾差、负数、越界校验）、`seed` 长整型输入、`ⓘ` Sheet 参数说明 + 恢复此项默认、NNAPI 不可用禁用、量化与精度不匹配红字、改 `RELOAD_REQUIRED` 项触发底部「有更改未生效 + 重载引擎」反色条、点重载后 `pendingReload` 清除、右上 `⋯` 的恢复默认 / 导出配置 / 导入配置（SAF）。
- 历史：行内播放、`清空` 二次确认、`删除记录` 二次确认。
- 返回手势优先级：收起键盘 > 关 Sheet/Dialog > 关高级面板 > 克隆退回音色库 > 非 STUDIO 回 STUDIO > 退到后台（先 Read `MainActivity.kt` 确认 controller 生命周期，验证草稿保留）。
- **浅色模式全套页面截图**（目前只有隐私门浅色）；同时验证应用内主题分段器优先于系统设置。

---

## 七、静态验收与收尾（`docs/ui-spec.md` 红线）

- Python 全量搜 `app/src/main/java/com/audio8/tts/ui/**/*.kt`：无旧彩色 hex（如 `C6EE3A`）、无 `Tone.`、无 `eyebrow`、无彩色 `Brush` 渐变（仅允许同色黑白透明度渐隐）、无散落 `tween(220)`/`tween(300)` 魔法值（必须走 `MonoMotion`）。
- 确认 `engine/`、`core/`、`MainActivity.kt`、`AppSettingsCodec.kt` 未改动。
- 解析 `app/build/test-results/testDebugUnitTest/*.xml`、`core/build/test-results/test/*.xml`、`engine/build/test-results/test/*.xml` 核对测试总数与 0 失败（或用 `--rerun` 强跑）。
- 每页 `@Preview` 覆盖 Light / Dark × 空态 / 正常 / 进行中 / 错误。
- 清理：`D:\github\3\build_debug.log`、`D:\github\3\unit_test.log`、`screenshots/mono/*.xml`（截图保留）。

---

## 八、最终回复用户时必须包含

重写范围与架构边界（未经 `engine/`、`core/`）、`docs/ui-spec.md` 规约、编译与单测结果、模拟器逐页实测结论（深浅色）、以及**如实说明的环境限制**：模拟器只有 2.5 GB 内存且无真实扬声器/麦克风，0.1B 首次合成在无 KVM 的模拟器上极慢（本次 `预编码` 阶段因 prefill 逐列串行约 4.5–5 分钟，`生成中` 约 1 秒/帧；README 8.2 有背景），音色编码的内存峰值问题已按 LMK 根因修复但真机需复核。不要夸大。

图片用 `<RichMediaCard>`（本地绝对路径字符串），文档/文件用 `present_files`。
