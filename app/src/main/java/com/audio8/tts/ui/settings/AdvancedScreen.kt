package com.audio8.tts.ui.settings

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.audio8.tts.ui.AdvancedParamKey
import com.audio8.tts.ui.AdvancedParameterInfo
import com.audio8.tts.ui.AdvancedParameters
import com.audio8.tts.ui.AppSettings
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.InferenceBackendOption
import com.audio8.tts.ui.QuantizationOption
import com.audio8.tts.ui.SettingApplyMode
import com.audio8.tts.ui.ThemeMode
import com.audio8.tts.ui.components.MonoConfirmDialog
import com.audio8.tts.ui.components.MonoDropdownMenu
import com.audio8.tts.ui.components.MonoFactRow
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoIconButton
import com.audio8.tts.ui.components.MonoIcons
import com.audio8.tts.ui.components.MonoLongInputDialog
import com.audio8.tts.ui.components.MonoNumericControlRow
import com.audio8.tts.ui.components.MonoSectionHeader
import com.audio8.tts.ui.components.MonoSegmented
import com.audio8.tts.ui.components.MonoSheet
import com.audio8.tts.ui.components.MonoSwitch
import com.audio8.tts.ui.components.MonoTextButton
import com.audio8.tts.ui.components.MonoTopBar
import com.audio8.tts.ui.components.monoPlainClickable
import com.audio8.tts.ui.components.MonoSecondaryButton
import com.audio8.tts.ui.components.ParamVisualizer
import com.audio8.tts.ui.components.PitchPreview
import com.audio8.tts.ui.components.SpeechRatePreview
import com.audio8.tts.ui.components.ToneCurveMorph
import com.audio8.tts.ui.components.monoClickable
import com.audio8.tts.ui.isModelInstalled
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoMotion
import com.audio8.tts.ui.theme.MonoTheme
import com.audio8.tts.ui.theme.MonoType
import java.util.Locale
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding

@Composable
fun AdvancedScreen(
    state: Audio8UiState,
    actions: Audio8Actions,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    val s = state.settings
    val d = AppSettings.Default

    var menuOpen by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var infoKey by remember { mutableStateOf<AdvancedParamKey?>(null) }

    fun resetOne(key: AdvancedParamKey) {
        when (key) {
            AdvancedParamKey.MODEL -> if (state.isModelInstalled(Audio8ModelId.PREVIEW_0_1B) && state.currentModel != Audio8ModelId.PREVIEW_0_1B) {
                actions.onSelectModel(Audio8ModelId.PREVIEW_0_1B)
            }
            AdvancedParamKey.BACKEND -> actions.onBackendChange(d.backend)
            AdvancedParamKey.QUANTIZATION -> actions.onQuantizationChange(d.quantization)
            AdvancedParamKey.THREADS -> actions.onThreadsChange(d.threads)
            AdvancedParamKey.SAMPLE_RATE -> actions.onSampleRateChange(d.sampleRate)
            AdvancedParamKey.SPEECH_RATE -> actions.onSpeechRateChange(d.speechRate)
            AdvancedParamKey.PITCH_SEMITONES -> actions.onPitchSemitonesChange(d.pitchSemitones)
            AdvancedParamKey.VOLUME_NORMALIZATION -> actions.onVolumeNormalizationChange(d.volumeNormalization)
            AdvancedParamKey.TONE -> actions.onToneChange(d.tone)
            AdvancedParamKey.TEMPERATURE -> actions.onTemperatureChange(d.temperature)
            AdvancedParamKey.TOP_P -> actions.onTopPChange(d.topP)
            AdvancedParamKey.TOP_K -> actions.onTopKChange(d.topK)
            AdvancedParamKey.REPETITION_PENALTY -> actions.onRepetitionPenaltyChange(d.repetitionPenalty)
            AdvancedParamKey.SEED -> actions.onSeedChange(d.seed)
            AdvancedParamKey.CHUNK_FRAMES -> actions.onChunkFramesChange(d.chunkFrames)
            AdvancedParamKey.STREAMING -> actions.onStreamingChange(d.streaming)
            AdvancedParamKey.MAX_FRAMES -> actions.onMaxFramesChange(d.maxFrames)
        }
    }

    Box(
        modifier
            .fillMaxSize()
            .background(c.bg)
            .windowInsetsPadding(
                androidx.compose.foundation.layout.WindowInsets.statusBars
                    .union(androidx.compose.foundation.layout.WindowInsets.navigationBars)
                    .union(androidx.compose.foundation.layout.WindowInsets.ime),
            ),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = MonoDimens.maxContentWidth).fillMaxWidth().fillMaxSize()) {
            MonoTopBar(
                title = "高级参数",
                onBack = actions.onCloseAdvanced,
                actions = {
                    Box {
                        MonoIconButton(
                            icon = MonoIcons.More,
                            contentDescription = "更多操作",
                            onClick = { menuOpen = true },
                            tint = c.fg,
                        )
                        MonoDropdownMenu(
                            expanded = menuOpen,
                            onDismiss = { menuOpen = false },
                            items = listOf(
                                Triple("恢复默认", true) {
                                    menuOpen = false
                                    showResetConfirm = true
                                },
                                Triple("导出配置", true) {
                                    menuOpen = false
                                    actions.onExportConfig()
                                },
                                Triple("导入配置", true) {
                                    menuOpen = false
                                    actions.onImportConfig()
                                },
                            ),
                        )
                    }
                },
            )

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MonoDimens.pageHorizontal)
                    .padding(bottom = MonoDimens.spaceXL),
            ) {
                if (!state.config.importError.isNullOrBlank()) {
                    Text(
                        state.config.importError!!,
                        style = MonoType.meta,
                        color = c.danger,
                        modifier = Modifier.fillMaxWidth().padding(top = MonoDimens.spaceM, bottom = 2.dp),
                    )
                }
                if (!state.config.importNotice.isNullOrBlank()) {
                    Text(
                        state.config.importNotice!!,
                        style = MonoType.monoSmall,
                        color = c.fgSecondary,
                        modifier = Modifier.fillMaxWidth().padding(top = MonoDimens.spaceM, bottom = 2.dp),
                    )
                }

                // Group 1: 模型与运行时
                MonoSectionHeader("模型与运行时")

                ParamSegmentRow(
                    label = AdvancedParameters.info(AdvancedParamKey.MODEL).label,
                    options = listOf("0.1B", "0.6B"),
                    selectedIndex = if (state.currentModel == Audio8ModelId.PREVIEW_0_6B) 1 else 0,
                    enabledOptions = listOf(
                        state.isModelInstalled(Audio8ModelId.PREVIEW_0_1B) && !state.synthesis.phase.isActive,
                        state.isModelInstalled(Audio8ModelId.PREVIEW_0_6B) && !state.synthesis.phase.isActive,
                    ),
                    onSelect = { idx ->
                        val target = if (idx == 0) Audio8ModelId.PREVIEW_0_1B else Audio8ModelId.PREVIEW_0_6B
                        if (target != state.currentModel) actions.onSelectModel(target)
                    },
                    onInfo = { infoKey = AdvancedParamKey.MODEL },
                )

                ParamSegmentRow(
                    label = AdvancedParameters.info(AdvancedParamKey.BACKEND).label,
                    options = listOf("CPU", "NNAPI"),
                    selectedIndex = if (s.backend == InferenceBackendOption.NNAPI) 1 else 0,
                    enabledOptions = listOf(true, state.hardware.nnapiAvailable == true),
                    onSelect = { idx ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        actions.onBackendChange(if (idx == 1) InferenceBackendOption.NNAPI else InferenceBackendOption.CPU)
                    },
                    onInfo = { infoKey = AdvancedParamKey.BACKEND },
                )

                ParamSegmentRow(
                    label = AdvancedParameters.info(AdvancedParamKey.QUANTIZATION).label,
                    options = listOf("auto", "INT8", "INT4"),
                    selectedIndex = QuantizationOption.entries.indexOf(s.quantization).coerceAtLeast(0),
                    enabledOptions = listOf(true, true, true),
                    onSelect = { idx ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        actions.onQuantizationChange(QuantizationOption.entries[idx])
                    },
                    onInfo = { infoKey = AdvancedParamKey.QUANTIZATION },
                    footer = quantizationMismatchText(state),
                )

                MonoNumericControlRow(
                    label = AdvancedParameters.info(AdvancedParamKey.THREADS).label,
                    valueText = "${s.threads}",
                    value = s.threads.toFloat(),
                    valueRange = 1f..8f,
                    step = 1f,
                    decimals = 0,
                    onValueChange = { actions.onThreadsChange(it.roundToInt()) },
                    onInfo = { infoKey = AdvancedParamKey.THREADS },
                )

                // Group 2: 音频输出
                MonoSectionHeader("音频输出")

                ParamSegmentRow(
                    label = AdvancedParameters.info(AdvancedParamKey.SAMPLE_RATE).label,
                    options = listOf("16k", "24k", "44.1k", "48k"),
                    selectedIndex = when (s.sampleRate) {
                        16000 -> 0
                        24000 -> 1
                        44100 -> 2
                        48000 -> 3
                        else -> 2
                    },
                    enabledOptions = listOf(true, true, true, true),
                    onSelect = { idx ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        actions.onSampleRateChange(listOf(16000, 24000, 44100, 48000)[idx])
                    },
                    onInfo = { infoKey = AdvancedParamKey.SAMPLE_RATE },
                )

                MonoNumericControlRow(
                    label = AdvancedParameters.info(AdvancedParamKey.SPEECH_RATE).label,
                    valueText = String.format(Locale.US, "%.2f×", s.speechRate),
                    value = s.speechRate,
                    valueRange = 0.5f..2.0f,
                    step = 0.05f,
                    decimals = 2,
                    onValueChange = actions.onSpeechRateChange,
                    onInfo = { infoKey = AdvancedParamKey.SPEECH_RATE },
                    preview = {
                        SpeechRatePreview(
                            speechRate = s.speechRate,
                            modifier = Modifier.fillMaxWidth().height(24.dp).padding(horizontal = 44.dp),
                        )
                    },
                )

                MonoNumericControlRow(
                    label = AdvancedParameters.info(AdvancedParamKey.PITCH_SEMITONES).label,
                    valueText = if (s.pitchSemitones > 0f) "+${s.pitchSemitones.roundToInt()}" else "${s.pitchSemitones.roundToInt()}",
                    value = s.pitchSemitones,
                    valueRange = -12f..12f,
                    step = 1f,
                    decimals = 0,
                    onValueChange = actions.onPitchSemitonesChange,
                    onInfo = { infoKey = AdvancedParamKey.PITCH_SEMITONES },
                    preview = {
                        PitchPreview(
                            semitones = s.pitchSemitones,
                            modifier = Modifier.fillMaxWidth().height(26.dp).padding(horizontal = 44.dp),
                        )
                    },
                )

                ParamSwitchRow(
                    label = AdvancedParameters.info(AdvancedParamKey.VOLUME_NORMALIZATION).label,
                    checked = s.volumeNormalization,
                    onCheckedChange = actions.onVolumeNormalizationChange,
                    onInfo = { infoKey = AdvancedParamKey.VOLUME_NORMALIZATION },
                )

                ParamSegmentRow(
                    label = AdvancedParameters.info(AdvancedParamKey.TONE).label,
                    options = com.audio8.tts.audio.TonePreset.entries.map { it.label },
                    selectedIndex = s.tone.ordinal.coerceIn(0, com.audio8.tts.audio.TonePreset.entries.size - 1),
                    enabledOptions = List(com.audio8.tts.audio.TonePreset.entries.size) { true },
                    onSelect = { idx ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        actions.onToneChange(com.audio8.tts.audio.TonePreset.entries[idx])
                    },
                    onInfo = { infoKey = AdvancedParamKey.TONE },
                    preview = {
                        ToneCurveMorph(
                            tone = s.tone,
                            modifier = Modifier.fillMaxWidth().height(52.dp).padding(top = 4.dp),
                        )
                    },
                )

                // Group 3: 采样
                MonoSectionHeader("采样")

                MonoNumericControlRow(
                    label = "temperature",
                    valueText = String.format(Locale.US, "%.2f", s.temperature),
                    value = s.temperature,
                    valueRange = 0.1f..2.0f,
                    step = 0.05f,
                    decimals = 2,
                    onValueChange = actions.onTemperatureChange,
                    onInfo = { infoKey = AdvancedParamKey.TEMPERATURE },
                )

                MonoNumericControlRow(
                    label = "top_p",
                    valueText = String.format(Locale.US, "%.2f", s.topP),
                    value = s.topP,
                    valueRange = 0.05f..1.0f,
                    step = 0.01f,
                    decimals = 2,
                    onValueChange = actions.onTopPChange,
                    onInfo = { infoKey = AdvancedParamKey.TOP_P },
                )

                MonoNumericControlRow(
                    label = "top_k",
                    valueText = "${s.topK}",
                    value = s.topK.toFloat(),
                    valueRange = 1f..200f,
                    step = 1f,
                    decimals = 0,
                    onValueChange = { actions.onTopKChange(it.roundToInt()) },
                    onInfo = { infoKey = AdvancedParamKey.TOP_K },
                )

                MonoNumericControlRow(
                    label = "repetition_penalty",
                    valueText = String.format(Locale.US, "%.2f", s.repetitionPenalty),
                    value = s.repetitionPenalty,
                    valueRange = 0.8f..2.0f,
                    step = 0.05f,
                    decimals = 2,
                    onValueChange = actions.onRepetitionPenaltyChange,
                    onInfo = { infoKey = AdvancedParamKey.REPETITION_PENALTY },
                )

                SeedRow(
                    label = "seed",
                    seed = s.seed,
                    onSeedChange = actions.onSeedChange,
                    onInfo = { infoKey = AdvancedParamKey.SEED },
                )

                // Group 4: 流式与上限
                MonoSectionHeader("流式与上限")

                MonoNumericControlRow(
                    label = AdvancedParameters.info(AdvancedParamKey.CHUNK_FRAMES).label,
                    valueText = "${s.chunkFrames}",
                    value = s.chunkFrames.toFloat(),
                    valueRange = 4f..128f,
                    step = 1f,
                    decimals = 0,
                    onValueChange = { actions.onChunkFramesChange(it.roundToInt()) },
                    onInfo = { infoKey = AdvancedParamKey.CHUNK_FRAMES },
                    contentAlpha = if (s.streaming) 1f else 0.45f,
                )

                ParamSwitchRow(
                    label = AdvancedParameters.info(AdvancedParamKey.STREAMING).label,
                    checked = s.streaming,
                    onCheckedChange = actions.onStreamingChange,
                    onInfo = { infoKey = AdvancedParamKey.STREAMING },
                )

                MonoNumericControlRow(
                    label = AdvancedParameters.info(AdvancedParamKey.MAX_FRAMES).label,
                    valueText = "${s.maxFrames}",
                    value = s.maxFrames.toFloat(),
                    valueRange = 32f..1024f,
                    step = 1f,
                    decimals = 0,
                    onValueChange = { actions.onMaxFramesChange(it.roundToInt()) },
                    onInfo = { infoKey = AdvancedParamKey.MAX_FRAMES },
                )
            }

            // Bottom reload bar (pushes content rather than covering it)
            AnimatedVisibility(
                visible = state.pendingReload,
                enter = expandVertically(MonoMotion.expandSize) + fadeIn(MonoMotion.crossfade),
                exit = shrinkVertically(MonoMotion.expandSize) + fadeOut(MonoMotion.crossfade),
            ) {
                Box(Modifier.fillMaxWidth().padding(horizontal = MonoDimens.pageHorizontal).padding(top = MonoDimens.spaceXS, bottom = MonoDimens.spaceM)) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                            .background(c.fg)
                            .heightIn(min = MonoDimens.rowHeight)
                            .padding(horizontal = MonoDimens.pageHorizontal, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("待重载", style = MonoType.bodyMedium, color = c.bg, modifier = Modifier.weight(1f))
                        val canReload = !state.synthesis.phase.isActive
                        Box(
                            Modifier
                                .heightIn(min = MonoDimens.iconButton)
                                .clip(CircleShape)
                                .background(c.bg.copy(alpha = if (canReload) 1f else 0.6f))
                                .monoPlainClickable(enabled = canReload, onClickLabel = "重载引擎") {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    actions.onReloadEngine()
                                }
                                .padding(horizontal = MonoDimens.spaceXL, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("重载", style = MonoType.button, color = c.fg, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }

    if (showResetConfirm) {
        MonoConfirmDialog(
            title = "恢复全部默认",
            message = "将 ${AdvancedParameters.ALL.size} 项参数恢复为官方默认值（含模型偏好 0.1B）。",
            confirmText = "恢复默认",
            onConfirm = {
                actions.onResetAdvancedSettings()
                showResetConfirm = false
            },
            onDismiss = { showResetConfirm = false },
        )
    }

    infoKey?.let { key ->
        val info = AdvancedParameters.info(key)
        MonoSheet(title = info.label, onDismiss = { infoKey = null }) {
            ParamVisualizer(
                key = key,
                state = state,
                modifier = Modifier.fillMaxWidth(),
            )
            if (key == AdvancedParamKey.BACKEND && state.hardware.nnapiAvailable != true) {
                Spacer(Modifier.height(MonoDimens.spaceL))
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(c.tonal)
                        .semantics { contentDescription = state.hardware.nnapiNote ?: "NNAPI 不可用" }
                        .padding(horizontal = MonoDimens.spaceL, vertical = MonoDimens.spaceS),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(c.fgSecondary))
                    Spacer(Modifier.width(MonoDimens.spaceS))
                    Text("当前设备未开放 NNAPI 加速", style = MonoType.label, color = c.fgSecondary, maxLines = 1)
                }
            }
            Spacer(Modifier.height(MonoDimens.spaceL))
            MonoFactRow("范围", info.range, monoValue = false)
            MonoFactRow("默认值", info.defaultValue, monoValue = false)
            MonoFactRow("生效方式", info.applyMode.label, monoValue = false)
            Spacer(Modifier.height(MonoDimens.spaceL))
            MonoSecondaryButton(
                text = "恢复此项默认",
                onClick = {
                    resetOne(key)
                    infoKey = null
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun GroupHairline() {
    Spacer(Modifier.height(4.dp))
}

private fun quantizationMismatchText(state: Audio8UiState): String? {
    val q = state.settings.quantization
    if (q == QuantizationOption.AUTO) return null
    val official = state.currentModel.quantization
    if (q.label == official) return null
    return "${q.label} 与当前 ${state.currentModel.shortName} 精度 ${official} 不匹配"
}

@Composable
private fun ParamLabel(label: String, onInfo: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalMonoColors.current
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MonoType.bodyMedium, color = c.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        MonoIconButton(
            icon = MonoIcons.Info,
            contentDescription = "查看 $label 说明",
            onClick = onInfo,
            tint = c.fgSecondary,
            iconSize = MonoDimens.iconSmall,
            size = MonoDimens.iconButtonSmall,
        )
    }
}

@Composable
private fun ParamSegmentRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    enabledOptions: List<Boolean>,
    onSelect: (Int) -> Unit,
    onInfo: () -> Unit,
    footer: String? = null,
    preview: (@Composable () -> Unit)? = null,
) {
    val c = LocalMonoColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = MonoDimens.spaceS)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ParamLabel(label, onInfo)
        }
        MonoSegmented(
            options = options,
            selectedIndex = selectedIndex,
            onSelect = { idx ->
                if (idx != selectedIndex) onSelect(idx)
            },
            modifier = Modifier.fillMaxWidth(),
            enabledOptions = enabledOptions,
        )
        if (preview != null) {
            Spacer(Modifier.height(MonoDimens.spaceXS))
            preview()
        }
        if (footer != null) {
            Spacer(Modifier.height(MonoDimens.spaceXS))
            Text(footer, style = MonoType.meta, color = c.danger, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ParamSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onInfo: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = MonoDimens.rowHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ParamLabel(label, onInfo, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(MonoDimens.spaceS))
        MonoSwitch(checked = checked, onCheckedChange = onCheckedChange, contentDescription = label)
    }
}

@Composable
private fun SeedRow(
    label: String,
    seed: Long,
    onSeedChange: (Long) -> Unit,
    onInfo: () -> Unit,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    var dialogOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(vertical = MonoDimens.spaceS)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ParamLabel(label, onInfo, modifier = Modifier.weight(1f))
            Box(
                Modifier
                    .heightIn(min = MonoDimens.controlCompact)
                    .widthIn(min = 88.dp)
                    .clip(CircleShape)
                    .background(c.tonal)
                    .monoPlainClickable(onClickLabel = "输入随机种子") { dialogOpen = true }
                    .padding(horizontal = MonoDimens.spaceM, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(seed.toString(), style = MonoType.monoValue, color = c.fg, maxLines = 1)
            }
            Spacer(Modifier.width(MonoDimens.spaceS))
            MonoIconButton(
                icon = MonoIcons.Minus,
                contentDescription = "减小 seed",
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSeedChange((seed - 1L).coerceAtLeast(0L))
                },
                enabled = seed > 0L,
                tint = c.fgSecondary,
                filled = true,
            )
            MonoIconButton(
                icon = MonoIcons.Plus,
                contentDescription = "增大 seed",
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSeedChange((seed + 1L).coerceAtMost(4294967295L))
                },
                enabled = seed < 4294967295L,
                tint = c.fgSecondary,
                filled = true,
            )
        }
    }

    if (dialogOpen) {
        MonoLongInputDialog(
            title = label,
            initialValue = seed,
            min = 0L,
            max = 4294967295L,
            onConfirm = {
                onSeedChange(it)
                dialogOpen = false
            },
            onDismiss = { dialogOpen = false },
        )
    }
}

@Preview(name = "Advanced Dark Reload", showBackground = true, backgroundColor = 0xFF000000, widthDp = 393, heightDp = 852)
@Composable
private fun AdvancedDarkPreview() {
    MonoTheme(ThemeMode.DARK) {
        AdvancedScreen(
            state = Audio8UiState(
                privacyAccepted = true,
                advancedUnlocked = true,
                advancedOpen = true,
                pendingReload = true,
                settings = AppSettings.Default.copy(temperature = 0.85f, speechRate = 1.15f),
                hardware = com.audio8.tts.ui.HardwareSnapshot(detected = true, nnapiAvailable = false, nnapiNote = "模拟器不支持 NNAPI"),
            ),
            actions = Audio8Actions(),
        )
    }
}
