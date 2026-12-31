package com.audio8.tts.ui.studio

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.LightModelStatus
import com.audio8.tts.ui.PlaybackTarget
import com.audio8.tts.ui.QualityModelStatus
import com.audio8.tts.ui.SynthesisPhase
import com.audio8.tts.ui.VoiceProfile
import com.audio8.tts.ui.canSynthesize
import com.audio8.tts.ui.compatibleVoices
import com.audio8.tts.ui.isModelInstalled
import com.audio8.tts.ui.isModelReady
import com.audio8.tts.ui.isResultPlaying
import com.audio8.tts.ui.resultReady
import com.audio8.tts.ui.selectedVoice
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoIconButton
import com.audio8.tts.ui.components.MonoIcons
import com.audio8.tts.ui.components.MonoInfoSheet
import com.audio8.tts.ui.components.MonoLinearProgress
import com.audio8.tts.ui.components.MonoPrimaryButton
import com.audio8.tts.ui.components.MonoPulseDot
import com.audio8.tts.ui.components.MonoSecondaryButton
import com.audio8.tts.ui.components.MonoTextButton
import com.audio8.tts.ui.components.MonoTopBar
import com.audio8.tts.ui.components.SynthWaveStage
import com.audio8.tts.ui.components.monoBottomBorder
import com.audio8.tts.ui.components.monoClickable
import com.audio8.tts.ui.components.monoPlainClickable
import com.audio8.tts.ui.theme.LocalAnimationsEnabled
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoMotion
import com.audio8.tts.ui.theme.MonoType
import java.util.Locale
import androidx.compose.ui.draw.drawBehind

private enum class StudioSheet { MODEL, VOICE, SOUND, DETAILS }

@Composable
fun StudioScreen(
    state: Audio8UiState,
    actions: Audio8Actions,
    onOpenModelsPage: () -> Unit,
    onOpenClonePage: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    val syn = state.synthesis
    val phase = syn.phase
    val result = syn.result

    var activeSheet by rememberSaveable { mutableStateOf<StudioSheet?>(null) }
    var showFallbackDetail by rememberSaveable { mutableStateOf(false) }

    Box(
        modifier = modifier.fillMaxSize().background(c.bg),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().fillMaxHeight()) {
            // Top bar: model capsule + settings icon
            Row(
                Modifier.fillMaxWidth().height(58.dp).padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModelCapsule(state = state, onClick = { activeSheet = StudioSheet.MODEL })
                Spacer(Modifier.weight(1f))
                MonoIconButton(
                    icon = MonoIcons.Settings,
                    contentDescription = "设置",
                    onClick = onOpenSettings,
                    tint = c.fgSecondary,
                    iconSize = 21.dp,
                )
            }

            // Auto-fallback narrow strip (animated in/out; keeps its last notice while collapsing)
            var lastFallback by remember { mutableStateOf(state.fallbackNotice) }
            state.fallbackNotice?.let { lastFallback = it }
            AnimatedVisibility(
                visible = state.fallbackNotice != null,
                enter = expandVertically(MonoMotion.expandSize) + fadeIn(MonoMotion.crossfade),
                exit = shrinkVertically(MonoMotion.expandSize) + fadeOut(MonoMotion.crossfade),
            ) {
                val notice = state.fallbackNotice ?: lastFallback ?: return@AnimatedVisibility
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 6.dp)
                        .border(1.dp, c.hairlineStrong, RoundedCornerShape(8.dp))
                        .padding(start = 12.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "已切至 ${notice.toModel.shortName}",
                        style = MonoType.label,
                        color = c.fg,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    MonoTextButton("详情", onClick = { showFallbackDetail = true }, color = c.fgSecondary)
                    MonoIconButton(
                        icon = MonoIcons.Close,
                        contentDescription = "关闭降级提示",
                        onClick = actions.onDismissFallbackNotice,
                        tint = c.fgSecondary,
                        iconSize = 16.dp,
                    )
                }
            }

            // Scrollable middle: voice selector, sound summary, text editor
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                SelectorRow(
                    label = "音色",
                    value = state.selectedVoice?.displayName ?: "选择音色",
                    valueMeta = state.selectedVoice?.takeIf { it.compatibleModel != state.currentModel }
                        ?.let { "需 ${it.compatibleModel.shortName}" },
                    onClick = { activeSheet = StudioSheet.VOICE },
                )
                MonoHairline(Modifier.padding(horizontal = 20.dp))
                SelectorRow(
                    label = "声音",
                    value = soundSummary(state),
                    onClick = { activeSheet = StudioSheet.SOUND },
                )
                MonoHairline(Modifier.padding(horizontal = 20.dp))

                StudioEditor(
                    text = syn.text,
                    enabled = true,
                    clearEnabled = !phase.isActive,
                    onTextChange = actions.onTextChange,
                    onClear = actions.onClearText,
                )
            }

            // Fixed bottom console: wave stage + primary action state machine
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 4.dp, bottom = 10.dp)) {
                SynthWaveStage(
                    state = state,
                    actions = actions,
                    onOpenDetails = { activeSheet = StudioSheet.DETAILS },
                    onRegenerate = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        actions.onSynthesize()
                    },
                )
                Spacer(Modifier.height(10.dp))

                // Model-level hard error line (only on actual failure)
                val modelError = when (state.currentModel) {
                    Audio8ModelId.PREVIEW_0_1B -> state.models.light.error.takeIf { state.models.light.status == LightModelStatus.FAILED }
                    Audio8ModelId.PREVIEW_0_6B -> state.models.quality.error.takeIf {
                        state.models.quality.status == QualityModelStatus.FAILED
                    }
                }
                if (modelError != null && phase != SynthesisPhase.ERROR) {
                    Text(
                        text = modelError,
                        style = MonoType.meta,
                        color = c.danger,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    )
                }

                StudioActionButtons(
                    state = state,
                    actions = actions,
                    onOpenModelsPage = onOpenModelsPage,
                    onOpenClonePage = onOpenClonePage,
                    onOpenVoiceSheet = { activeSheet = StudioSheet.VOICE },
                )
            }
        }
    }

    when (activeSheet) {
        StudioSheet.MODEL -> StudioModelSheet(
            state = state,
            actions = actions,
            onDismiss = { activeSheet = null },
            onOpenModelManager = {
                activeSheet = null
                onOpenModelsPage()
            },
        )
        StudioSheet.VOICE -> StudioVoiceSheet(
            state = state,
            actions = actions,
            onDismiss = { activeSheet = null },
            onOpenClone = {
                activeSheet = null
                onOpenClonePage()
            },
            onOpenModels = {
                activeSheet = null
                onOpenModelsPage()
            },
        )
        StudioSheet.SOUND -> StudioSoundSheet(
            state = state,
            actions = actions,
            onDismiss = { activeSheet = null },
        )
        StudioSheet.DETAILS -> StudioResultDetailsSheet(
            state = state,
            actions = actions,
            onDismiss = { activeSheet = null },
        )
        null -> Unit
    }

    if (showFallbackDetail) {
        MonoInfoSheet(
            title = "自动降级说明",
            body = state.fallbackNotice?.message.orEmpty(),
            onDismiss = { showFallbackDetail = false },
        )
    }
}

@Composable
private fun ModelCapsule(state: Audio8UiState, onClick: () -> Unit) {
    val c = LocalMonoColors.current
    val model = state.currentModel
    val ready = state.isModelReady(model)
    val installed = state.isModelInstalled(model)

    val statusSuffix = when {
        model == Audio8ModelId.PREVIEW_0_1B && state.models.light.status == LightModelStatus.DOWNLOADING -> {
            val l = state.models.light
            val p = if (l.totalBytes > 0) (l.downloadedBytes.toFloat() / l.totalBytes) else 0f
            "下载 ${(p * 100).toInt()}%"
        }
        model == Audio8ModelId.PREVIEW_0_1B && state.models.light.status == LightModelStatus.PAUSED -> "已暂停"
        model == Audio8ModelId.PREVIEW_0_1B && state.models.light.status == LightModelStatus.VERIFYING -> "校验中"
        model == Audio8ModelId.PREVIEW_0_1B && state.models.light.status == LightModelStatus.LOADING -> "载入中"
        model == Audio8ModelId.PREVIEW_0_1B && state.models.light.status == LightModelStatus.FAILED -> "异常"
        model == Audio8ModelId.PREVIEW_0_6B && state.models.quality.status == QualityModelStatus.DOWNLOADING -> {
            val q = state.models.quality
            val p = if (q.totalBytes > 0) (q.downloadedBytes.toFloat() / q.totalBytes) else 0f
            "下载 ${(p * 100).toInt()}%"
        }
        model == Audio8ModelId.PREVIEW_0_6B && state.models.quality.status == QualityModelStatus.PAUSED -> "已暂停"
        model == Audio8ModelId.PREVIEW_0_6B && state.models.quality.status == QualityModelStatus.VERIFYING -> "校验中"
        model == Audio8ModelId.PREVIEW_0_6B && state.models.quality.status == QualityModelStatus.LOADING -> "载入中"
        !installed -> "未下载"
        !ready -> "载入中"
        else -> model.quantization
    }

    val shape = RoundedCornerShape(8.dp)
    // Live progress fraction while the current model is downloading/verifying, else null.
    val activeProgress: Float? = when {
        model == Audio8ModelId.PREVIEW_0_1B && state.models.light.status == LightModelStatus.DOWNLOADING -> {
            val l = state.models.light
            if (l.totalBytes > 0) (l.downloadedBytes.toFloat() / l.totalBytes).coerceIn(0f, 1f) else null
        }
        model == Audio8ModelId.PREVIEW_0_6B && state.models.quality.status == QualityModelStatus.DOWNLOADING -> {
            val q = state.models.quality
            if (q.totalBytes > 0) (q.downloadedBytes.toFloat() / q.totalBytes).coerceIn(0f, 1f) else null
        }
        else -> null
    }
    val verifying = (model == Audio8ModelId.PREVIEW_0_1B && state.models.light.status == LightModelStatus.VERIFYING) ||
        (model == Audio8ModelId.PREVIEW_0_6B && state.models.quality.status == QualityModelStatus.VERIFYING)
    val loading = (model == Audio8ModelId.PREVIEW_0_1B && state.models.light.status == LightModelStatus.LOADING) ||
        (model == Audio8ModelId.PREVIEW_0_6B && state.models.quality.status == QualityModelStatus.LOADING)
    val dotColor by animateColorAsState(if (ready) c.fg else c.fgSecondary, MonoMotion.fastColor, label = "capsuleDot")

    Box(
        Modifier
            .heightIn(min = 44.dp)
            .sizeIn(minWidth = 48.dp)
            .clip(shape)
            .background(c.surface)
            .monoClickable(shape = shape, onClick = onClick)
            .border(1.dp, c.hairline, shape),
    ) {
        Row(
            Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonoPulseDot(pulsing = ready || loading, color = dotColor, coreSize = 6.dp)
            Spacer(Modifier.width(3.dp))
            Text(
                text = "${model.shortName} · $statusSuffix",
                style = MonoType.label,
                color = c.fg,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.width(4.dp))
            Icon(MonoIcons.ChevronDown, contentDescription = null, tint = c.fgSecondary, modifier = Modifier.size(16.dp))
        }
        if (activeProgress != null || verifying || loading) {
            MonoLinearProgress(
                progress = if (activeProgress != null) activeProgress else null,
                modifier = Modifier.align(Alignment.BottomCenter),
                color = c.fg,
                trackColor = Color.Transparent,
                height = 1.5.dp,
            )
        }
    }
}

@Composable
private fun SelectorRow(
    label: String,
    value: String,
    valueMeta: String? = null,
    onClick: () -> Unit,
) {
    val c = LocalMonoColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .monoClickable(shape = RectangleShape, onClick = onClick)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MonoType.label, color = c.fgSecondary, maxLines = 1)
        Spacer(Modifier.width(16.dp))
        if (valueMeta != null) {
            Text(valueMeta, style = MonoType.meta, color = c.fgSecondary, maxLines = 1)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = value,
            style = MonoType.label.copy(fontWeight = FontWeight.Normal),
            color = c.fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
        Spacer(Modifier.width(6.dp))
        Icon(MonoIcons.ChevronRight, contentDescription = null, tint = c.fgTertiary, modifier = Modifier.size(18.dp))
    }
}

private fun soundSummary(state: Audio8UiState): String {
    val s = state.settings
    val parts = ArrayList<String>()
    if (s.tone != com.audio8.tts.audio.TonePreset.NATURAL) parts.add(s.tone.label)
    parts.add(String.format(Locale.US, "%.2f×", s.speechRate))
    parts.add(state.synthesis.language.label)
    if (s.pitchSemitones != 0f) {
        val p = s.pitchSemitones.toInt()
        parts.add(if (p > 0) "+$p" else "$p")
    }
    if (s.streaming) parts.add("流式")
    return parts.joinToString(" · ")
}

@Composable
private fun StudioEditor(
    text: String,
    enabled: Boolean,
    clearEnabled: Boolean,
    onTextChange: (String) -> Unit,
    onClear: () -> Unit,
) {
    val c = LocalMonoColors.current
    var focused by remember { mutableStateOf(false) }
    val lineColor by animateColorAsState(
        targetValue = if (focused) c.fg.copy(alpha = 0.55f) else c.hairline,
        animationSpec = MonoMotion.fastColor,
        label = "editorLine",
    )
    val countColor by animateColorAsState(
        targetValue = if (text.length > 200) c.fg else c.fgSecondary,
        animationSpec = MonoMotion.fastColor,
        label = "editorCountColor",
    )

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 6.dp, bottom = 10.dp)
            .drawBehindBottomHairline(lineColor),
    ) {
        // "清空" slides in/out with the first/last character instead of popping the layout.
        AnimatedVisibility(
            visible = text.isNotEmpty(),
            enter = fadeIn(MonoMotion.fast) + expandVertically(MonoMotion.expandSize),
            exit = fadeOut(MonoMotion.fast) + shrinkVertically(MonoMotion.expandSize),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                MonoTextButton("清空", onClick = onClear, enabled = clearEnabled, color = c.fgSecondary)
            }
        }
        if (text.isEmpty()) Spacer(Modifier.height(14.dp))

        BasicTextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 124.dp)
                .onFocusChanged { focused = it.isFocused },
            enabled = enabled,
            textStyle = MonoType.body.copy(fontSize = 17.sp, lineHeight = 27.sp, color = c.fg),
            cursorBrush = SolidColor(c.fg),
            minLines = 4,
            maxLines = 10,
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopStart) {
                    if (text.isEmpty()) {
                        Text("输入要合成的文字", style = MonoType.body.copy(fontSize = 17.sp), color = c.fgTertiary)
                    }
                    inner()
                }
            },
        )
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.End) {
            if (text.isNotEmpty()) {
                val count = text.length
                Text(
                    text = if (count > 200) "$count / 200" else "$count",
                    style = MonoType.monoSmall,
                    color = countColor,
                )
            }
        }
    }
}

private fun Modifier.drawBehindBottomHairline(color: Color): Modifier =
    drawBehind {
        drawLine(color, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1f)
    }

@Composable
private fun StudioActionButtons(
    state: Audio8UiState,
    actions: Audio8Actions,
    onOpenModelsPage: () -> Unit,
    onOpenClonePage: () -> Unit,
    onOpenVoiceSheet: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val syn = state.synthesis
    val result = syn.result
    val canRegen = state.canSynthesize

    AnimatedContent(
        targetState = when {
            syn.phase.isActive -> "cancel"
            state.resultReady && result != null && syn.text == result.text -> "result"
            else -> "synth"
        },
        transitionSpec = {
            (fadeIn(com.audio8.tts.ui.theme.MonoMotion.crossfade) + slideInVertically { it / 5 })
                .togetherWith(fadeOut(com.audio8.tts.ui.theme.MonoMotion.crossfade) + slideOutVertically { -it / 5 })
        },
        label = "studioActions",
    ) { mode ->
        Column(Modifier.fillMaxWidth()) {
            when (mode) {
                "cancel" -> {
                    MonoSecondaryButton(
                        text = "取消",
                        onClick = actions.onCancelSynthesis,
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 52.dp,
                        strongBorder = true,
                        contentDescription = "取消合成",
                    )
                }
                "result" -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MonoPrimaryButton(
                            text = if (state.isResultPlaying) "停止" else "试听",
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                actions.onToggleResultPlayback()
                            },
                            modifier = Modifier.weight(1.25f),
                            minHeight = 52.dp,
                            contentDescription = if (state.isResultPlaying) "停止试听" else "试听合成结果",
                        )
                        MonoSecondaryButton(
                            text = "导出",
                            onClick = actions.onExportResultWav,
                            modifier = Modifier.weight(0.85f),
                            minHeight = 52.dp,
                        )
                        MonoSecondaryButton(
                            text = "分享",
                            onClick = actions.onShareResult,
                            modifier = Modifier.weight(0.85f),
                            minHeight = 52.dp,
                        )
                    }
                }
                else -> {
                    // If a previous result exists but text changed, keep compact access to it above the primary CTA.
                    if (state.resultReady && result != null) {
                        Row(
                            Modifier.fillMaxWidth().height(44.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MonoTextButton(
                                text = if (state.isResultPlaying) "停止播放" else "播放上次结果",
                                onClick = actions.onToggleResultPlayback,
                                color = LocalMonoColors.current.fgSecondary,
                            )
                            MonoTextButton("导出", onClick = actions.onExportResultWav, color = LocalMonoColors.current.fgSecondary)
                            MonoTextButton("分享", onClick = actions.onShareResult, color = LocalMonoColors.current.fgSecondary)
                        }
                        Spacer(Modifier.height(4.dp))
                    }

                    val model = state.currentModel
                    val light = state.models.light
                    val quality = state.models.quality
                    val modelBusy = (model == Audio8ModelId.PREVIEW_0_1B && light.status in listOf(LightModelStatus.VERIFYING, LightModelStatus.LOADING)) ||
                        (model == Audio8ModelId.PREVIEW_0_6B && quality.status in listOf(QualityModelStatus.VERIFYING, QualityModelStatus.LOADING))

                    when {
                        modelBusy -> {
                            MonoPrimaryButton("载入引擎", onClick = {}, enabled = false, loading = true, modifier = Modifier.fillMaxWidth())
                        }
                        model == Audio8ModelId.PREVIEW_0_1B && light.status == LightModelStatus.DOWNLOADING -> {
                            val p = if (light.totalBytes > 0) light.downloadedBytes.toFloat() / light.totalBytes else 0f
                            MonoSecondaryButton(
                                text = "下载中 ${(p * 100).toInt()}%",
                                onClick = onOpenModelsPage,
                                modifier = Modifier.fillMaxWidth(),
                                minHeight = 52.dp,
                                strongBorder = true,
                            )
                        }
                        model == Audio8ModelId.PREVIEW_0_1B && light.status == LightModelStatus.PAUSED && !state.isModelInstalled(model) -> {
                            MonoSecondaryButton(
                                text = "继续下载 0.1B",
                                onClick = onOpenModelsPage,
                                modifier = Modifier.fillMaxWidth(),
                                minHeight = 52.dp,
                                strongBorder = true,
                            )
                        }
                        model == Audio8ModelId.PREVIEW_0_1B && light.status == LightModelStatus.FAILED && !state.isModelInstalled(model) -> {
                            MonoPrimaryButton("重试下载", onClick = actions.onRetryLight, modifier = Modifier.fillMaxWidth())
                        }
                        model == Audio8ModelId.PREVIEW_0_6B && quality.status == QualityModelStatus.FAILED && !state.isModelInstalled(model) -> {
                            MonoPrimaryButton("重试下载", onClick = actions.onRetryQuality, modifier = Modifier.fillMaxWidth())
                        }
                        model == Audio8ModelId.PREVIEW_0_6B && quality.status == QualityModelStatus.DOWNLOADING -> {
                            val p = if (quality.totalBytes > 0) quality.downloadedBytes.toFloat() / quality.totalBytes else 0f
                            MonoSecondaryButton(
                                text = "下载中 ${(p * 100).toInt()}%",
                                onClick = onOpenModelsPage,
                                modifier = Modifier.fillMaxWidth(),
                                minHeight = 52.dp,
                                strongBorder = true,
                            )
                        }
                        model == Audio8ModelId.PREVIEW_0_6B && quality.status == QualityModelStatus.PAUSED && !state.isModelInstalled(model) -> {
                            MonoSecondaryButton(
                                text = "继续下载 0.6B",
                                onClick = onOpenModelsPage,
                                modifier = Modifier.fillMaxWidth(),
                                minHeight = 52.dp,
                                strongBorder = true,
                            )
                        }
                        !state.isModelInstalled(model) -> {
                            MonoPrimaryButton("下载 ${model.shortName}", onClick = onOpenModelsPage, modifier = Modifier.fillMaxWidth())
                        }
                        state.compatibleVoices.isEmpty() -> {
                            MonoPrimaryButton("新建音色", onClick = onOpenClonePage, modifier = Modifier.fillMaxWidth())
                        }
                        state.selectedVoice?.compatibleModel != model -> {
                            MonoPrimaryButton("选择音色", onClick = onOpenVoiceSheet, modifier = Modifier.fillMaxWidth())
                        }
                        state.resultReady && result != null -> {
                            MonoPrimaryButton(
                                text = "重新合成",
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    actions.onSynthesize()
                                },
                                enabled = canRegen,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        else -> {
                            MonoPrimaryButton(
                                text = "合成",
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    actions.onSynthesize()
                                },
                                enabled = state.canSynthesize,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Preview(name = "Studio Light Empty", showBackground = true, widthDp = 393, heightDp = 852)
@Composable
private fun StudioPreviewLight() {
    com.audio8.tts.ui.theme.MonoTheme(com.audio8.tts.ui.ThemeMode.LIGHT) {
        StudioScreen(
            state = Audio8UiState(
                privacyAccepted = true,
                voices = listOf(VoiceProfile("v1", "元气女声", "", Audio8ModelId.PREVIEW_0_1B, com.audio8.tts.ui.VoiceOrigin.DEFAULT, 5100)),
                selectedVoiceId = "v1",
            ),
            actions = Audio8Actions(),
            onOpenModelsPage = {},
            onOpenClonePage = {},
            onOpenSettings = {},
        )
    }
}

@Preview(name = "Studio Dark Completed", showBackground = true, backgroundColor = 0xFF000000, widthDp = 393, heightDp = 852)
@Composable
private fun StudioPreviewDarkResult() {
    com.audio8.tts.ui.theme.MonoTheme(com.audio8.tts.ui.ThemeMode.DARK) {
        StudioScreen(
            state = Audio8UiState(
                privacyAccepted = true,
                voices = listOf(VoiceProfile("v1", "元气女声", "", Audio8ModelId.PREVIEW_0_1B, com.audio8.tts.ui.VoiceOrigin.DEFAULT, 5100)),
                selectedVoiceId = "v1",
                models = com.audio8.tts.ui.ModelStoreState(
                    light = com.audio8.tts.ui.LightModelState(status = LightModelStatus.READY, loaded = true),
                ),
                synthesis = com.audio8.tts.ui.SynthesisState(
                    text = "所有计算均在本机完成。",
                    phase = SynthesisPhase.COMPLETED,
                    result = com.audio8.tts.ui.SynthesisResultInfo(
                        audioPath = "/nonexistent.wav",
                        durationMs = 3110L,
                        model = Audio8ModelId.PREVIEW_0_1B,
                        voiceId = "v1",
                        voiceName = "元气女声",
                        text = "所有计算均在本机完成。",
                    ),
                ),
            ),
            actions = Audio8Actions(),
            onOpenModelsPage = {},
            onOpenClonePage = {},
            onOpenSettings = {},
        )
    }
}
