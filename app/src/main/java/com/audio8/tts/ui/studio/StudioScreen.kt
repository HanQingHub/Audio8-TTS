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
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoMotion
import com.audio8.tts.ui.theme.MonoType
import java.util.Locale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.audio8.tts.ui.components.MonoActivityIndicator
import com.audio8.tts.ui.theme.MonoEasing
import kotlinx.coroutines.launch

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
                Modifier
                    .fillMaxWidth()
                    .height(MonoDimens.topBarHeight)
                    .padding(start = MonoDimens.pageHorizontal, end = MonoDimens.spaceM),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModelCapsule(state = state, onClick = { activeSheet = StudioSheet.MODEL })
                Spacer(Modifier.weight(1f))
                MonoIconButton(
                    icon = MonoIcons.Settings,
                    contentDescription = "设置",
                    onClick = onOpenSettings,
                    tint = c.fgSecondary,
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
                        .padding(bottom = 8.dp)
                        .clip(CircleShape)
                        .background(c.tonal)
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonoPulseDot(pulsing = false, color = c.fgSecondary, coreSize = 5.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "已切至 ${notice.toModel.shortName}",
                        style = MonoType.label,
                        color = c.fg,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    MonoIconButton(
                        icon = MonoIcons.Info,
                        contentDescription = "降级详情",
                        onClick = { showFallbackDetail = true },
                        tint = c.fgSecondary,
                        iconSize = MonoDimens.iconSmall,
                        size = MonoDimens.iconButtonSmall,
                    )
                    MonoIconButton(
                        icon = MonoIcons.Close,
                        contentDescription = "关闭降级提示",
                        onClick = actions.onDismissFallbackNotice,
                        tint = c.fgSecondary,
                        iconSize = MonoDimens.iconSmall,
                        size = MonoDimens.iconButtonSmall,
                    )
                }
            }

            // Scrollable middle: voice selector, sound summary, text editor
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                SelectorRow(
                    label = "音色",
                    value = state.selectedVoice?.displayName ?: "选择音色",
                    valueMeta = state.selectedVoice?.takeIf { it.compatibleModel != state.currentModel }
                        ?.let { it.compatibleModel.shortName },
                    onClick = { activeSheet = StudioSheet.VOICE },
                )
                SelectorRow(
                    label = "声音",
                    value = soundSummary(state),
                    onClick = { activeSheet = StudioSheet.SOUND },
                )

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

    val shape = CircleShape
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
            .heightIn(min = MonoDimens.controlCompact)
            .sizeIn(minWidth = 56.dp)
            .monoClickable(shape = shape, scaleOnPress = 0.95f, onClick = onClick)
            .background(c.tonal, shape),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.padding(horizontal = MonoDimens.spaceM, vertical = MonoDimens.spaceS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonoPulseDot(pulsing = ready || loading || verifying, color = dotColor, coreSize = 6.dp)
            Spacer(Modifier.width(MonoDimens.spaceXS))
            Text(
                text = "${model.shortName} · $statusSuffix",
                style = MonoType.label,
                color = c.fg,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.width(2.dp))
            Icon(MonoIcons.ChevronDown, contentDescription = null, tint = c.fgSecondary, modifier = Modifier.size(MonoDimens.iconSmall))
        }
        if (activeProgress != null || verifying || loading) {
            MonoLinearProgress(
                progress = activeProgress,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = MonoDimens.spaceM, vertical = MonoDimens.spaceXS)
                    .height(2.dp),
                color = c.fg,
                trackColor = Color.Transparent,
                height = 2.dp,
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
            .padding(horizontal = MonoDimens.listRowInset, vertical = 1.dp)
            .height(MonoDimens.rowHeightCompact)
            .monoClickable(
                shape = RoundedCornerShape(MonoDimens.radiusCard),
                pressOverlay = false,
                scaleOnPress = 0.985f,
                onClick = onClick,
            )
            .padding(start = MonoDimens.listRowStart, end = MonoDimens.spaceM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MonoType.label, color = c.fgSecondary, maxLines = 1)
        Spacer(Modifier.width(MonoDimens.spaceM))
        if (valueMeta != null) {
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(c.tonalStrong)
                    .padding(horizontal = MonoDimens.spaceS, vertical = 2.dp),
            ) {
                Text(valueMeta, style = MonoType.monoSmall, color = c.fgSecondary, maxLines = 1)
            }
            Spacer(Modifier.width(MonoDimens.spaceS))
        }
        Text(
            text = value,
            style = MonoType.bodyMedium,
            color = c.fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
        Spacer(Modifier.width(MonoDimens.spaceXS))
        Icon(MonoIcons.ChevronRight, contentDescription = null, tint = c.fgTertiary, modifier = Modifier.size(MonoDimens.iconSmall))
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
    val countColor by animateColorAsState(
        targetValue = if (text.length > 200) c.danger else c.fgSecondary,
        animationSpec = MonoMotion.fastColor,
        label = "editorCountColor",
    )

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 8.dp, bottom = 4.dp),
    ) {
        BasicTextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 112.dp),
            enabled = enabled,
            textStyle = MonoType.body.copy(color = c.fg),
            cursorBrush = SolidColor(c.fg),
            minLines = 4,
            maxLines = 10,
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopStart) {
                    if (text.isEmpty()) {
                        Text("输入要合成的文字", style = MonoType.body, color = c.fgTertiary)
                    }
                    inner()
                }
            },
        )
        Row(
            Modifier.fillMaxWidth().height(MonoDimens.rowHeightCompact),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedVisibility(
                visible = text.isNotEmpty(),
                enter = fadeIn(MonoMotion.fast),
                exit = fadeOut(MonoMotion.fast),
            ) {
                Text(
                    text = "${text.length}",
                    style = MonoType.monoSmall,
                    color = countColor,
                )
            }
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(
                visible = text.isNotEmpty(),
                enter = fadeIn(MonoMotion.fast) + scaleIn(MonoMotion.chipPop, initialScale = 0.5f),
                exit = fadeOut(MonoMotion.fast) + scaleOut(MonoMotion.fast, targetScale = 0.5f),
            ) {
                MonoIconButton(
                    icon = MonoIcons.Close,
                    contentDescription = "清空文字",
                    onClick = onClear,
                    enabled = clearEnabled,
                    size = MonoDimens.iconButtonSmall,
                    iconSize = MonoDimens.iconSmall,
                    tint = c.fgSecondary,
                    filled = true,
                )
            }
        }
    }
}

@Composable
private fun DockCircleButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    desc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    spinOnClick: Boolean = false,
    badge: Boolean = false,
) {
    val c = LocalMonoColors.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val spin = remember { Animatable(0f) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed && enabled) 0.88f else 1f,
        animationSpec = if (pressed) MonoMotion.pressIn else MonoMotion.pressPop,
        label = "dockCirclePress",
    )
    Box(
        modifier
            .size(MonoDimens.touchMin)
            .graphicsLayer { scaleX = pressScale; scaleY = pressScale }
            .clip(CircleShape)
            .background(if (enabled) c.tonal else c.fg.copy(alpha = 0.04f))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClickLabel = desc,
                onClick = {
                    if (spinOnClick) {
                        val start = spin.value
                        scope.launch { spin.animateTo(start - 360f, tween(720, easing = MonoEasing.silky)) }
                    }
                    onClick()
                },
            )
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) c.fg else c.fgTertiary,
            modifier = Modifier
                .size(MonoDimens.icon)
                .graphicsLayer { rotationZ = if (spinOnClick) spin.value else 0f },
        )
        val badgeScale by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (badge) 1f else 0f,
            animationSpec = MonoMotion.pressPop,
            label = "dockBadgeScale",
        )
        if (badgeScale > 0.01f) {
            Canvas(
                Modifier
                    .matchParentSize()
                    .graphicsLayer { scaleX = badgeScale; scaleY = badgeScale },
            ) {
                val r = 4.2.dp.toPx()
                val cx = size.width - r - 3.5.dp.toPx()
                val cy = r + 3.5.dp.toPx()
                drawCircle(color = c.bg, radius = r + 1.8.dp.toPx(), center = Offset(cx, cy))
                drawCircle(color = c.fg, radius = r, center = Offset(cx, cy))
            }
        }
    }
}

@Composable
private fun StudioActionButtons(
    state: Audio8UiState,
    actions: Audio8Actions,
    onOpenModelsPage: () -> Unit,
    onOpenClonePage: () -> Unit,
    onOpenVoiceSheet: () -> Unit,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val syn = state.synthesis
    val result = syn.result
    val phase = syn.phase
    val model = state.currentModel

    val modelBusy = (model == Audio8ModelId.PREVIEW_0_1B && state.models.light.status in listOf(LightModelStatus.VERIFYING, LightModelStatus.LOADING)) ||
        (model == Audio8ModelId.PREVIEW_0_6B && state.models.quality.status in listOf(QualityModelStatus.VERIFYING, QualityModelStatus.LOADING))
    val downloading = (model == Audio8ModelId.PREVIEW_0_1B && state.models.light.status == LightModelStatus.DOWNLOADING) ||
        (model == Audio8ModelId.PREVIEW_0_6B && state.models.quality.status == QualityModelStatus.DOWNLOADING)

    val prereqLabel: String? = when {
        modelBusy || downloading -> null
        model == Audio8ModelId.PREVIEW_0_1B && state.models.light.status == LightModelStatus.FAILED && !state.isModelInstalled(model) -> "重试下载"
        model == Audio8ModelId.PREVIEW_0_6B && state.models.quality.status == QualityModelStatus.FAILED && !state.isModelInstalled(model) -> "重试下载"
        !state.isModelInstalled(model) -> "下载 ${model.shortName}"
        state.compatibleVoices.isEmpty() -> "新建音色"
        state.selectedVoice?.compatibleModel != model -> "选择音色"
        else -> null
    }

    when {
        prereqLabel != null -> {
            val click: () -> Unit = when (prereqLabel) {
                "重试下载" -> if (model == Audio8ModelId.PREVIEW_0_1B) actions.onRetryLight else actions.onRetryQuality
                "下载 ${model.shortName}" -> onOpenModelsPage
                "新建音色" -> onOpenClonePage
                else -> onOpenVoiceSheet
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                MonoPrimaryButton(
                    text = prereqLabel,
                    onClick = click,
                )
            }
        }
        modelBusy || downloading -> {
            val p = when (model) {
                Audio8ModelId.PREVIEW_0_1B -> {
                    val l = state.models.light
                    if (l.totalBytes > 0) (l.downloadedBytes.toFloat() / l.totalBytes).coerceIn(0f, 1f) else null
                }
                Audio8ModelId.PREVIEW_0_6B -> {
                    val q = state.models.quality
                    if (q.totalBytes > 0) (q.downloadedBytes.toFloat() / q.totalBytes).coerceIn(0f, 1f) else null
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    Modifier
                        .clip(CircleShape)
                        .background(c.tonal)
                        .monoPlainClickable(onClickLabel = "模型下载进度", onClick = onOpenModelsPage)
                        .padding(horizontal = 22.dp, vertical = 12.dp)
                        .widthIn(min = 84.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (p != null) {
                        Text("${(p * 100).toInt()}%", style = MonoType.button, color = c.fg)
                        Spacer(Modifier.width(12.dp))
                        Box(Modifier.width(40.dp)) {
                            MonoLinearProgress(progress = p, color = c.fg, trackColor = c.tonalStrong, height = 3.dp)
                        }
                    } else {
                        MonoActivityIndicator(modifier = Modifier.size(18.dp), color = c.fg)
                    }
                }
            }
        }
        else -> {
            val heroMode = when {
                phase.isActive -> "cancel"
                state.resultReady && result != null -> "result"
                else -> "synth"
            }
            val textDirty = result != null && heroMode == "result" && syn.text.trim() != result.text.trim()
            val canPlayResult = state.resultReady && result != null
            val heroDesc = when (heroMode) {
                "cancel" -> "取消合成"
                "result" -> if (state.isResultPlaying) "停止播放" else "播放结果"
                else -> "开始合成"
            }

            // Completion ripple animation trigger
            val ripple = remember { Animatable(1f) }
            androidx.compose.runtime.LaunchedEffect(phase, animationsEnabled) {
                if (phase == SynthesisPhase.COMPLETED && animationsEnabled) {
                    ripple.snapTo(0f)
                    ripple.animateTo(1f, tween(720, easing = MonoEasing.silky))
                }
            }
            val busyRot = rememberInfiniteTransition(label = "heroBusyRing")
            val busyAngle by busyRot.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(1350, easing = LinearEasing)),
                label = "busyAngle",
            )
            val playProgress = if (state.playback.durationMs > 0L) {
                (state.playback.positionMs.toFloat() / state.playback.durationMs).coerceIn(0f, 1f)
            } else 0f

            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DockCircleButton(
                    icon = MonoIcons.Download,
                    desc = "导出音频",
                    onClick = actions.onExportResultWav,
                    enabled = canPlayResult && !phase.isActive,
                )

                val heroInteraction = remember { MutableInteractionSource() }
                val heroPressed by heroInteraction.collectIsPressedAsState()
                val heroScale by androidx.compose.animation.core.animateFloatAsState(
                    targetValue = if (heroPressed) 0.92f else 1f,
                    animationSpec = if (heroPressed) MonoMotion.pressIn else MonoMotion.pressPop,
                    label = "heroScale",
                )
                val heroEnabled = when (heroMode) {
                    "cancel" -> true
                    "result" -> true
                    else -> state.canSynthesize
                }

                Box(
                    Modifier
                        .size(76.dp)
                        .semantics { contentDescription = heroDesc },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val strokeW = 2.2.dp.toPx()
                        val r = (size.minDimension / 2f) - 4.dp.toPx()
                        val tl = Offset(center.x - r, center.y - r)
                        val sz = androidx.compose.ui.geometry.Size(r * 2f, r * 2f)
                        if (phase.isActive) {
                            drawArc(
                                color = c.fg.copy(alpha = 0.42f),
                                startAngle = busyAngle,
                                sweepAngle = 115f,
                                useCenter = false,
                                topLeft = tl,
                                size = sz,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round),
                            )
                        } else if (heroMode == "result" && playProgress > 0.001f) {
                            drawArc(
                                color = c.fg.copy(alpha = 0.85f),
                                startAngle = -90f,
                                sweepAngle = 360f * playProgress,
                                useCenter = false,
                                topLeft = tl,
                                size = sz,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round),
                            )
                        }
                        if (ripple.value < 0.999f) {
                            val rv = ripple.value
                            val rr = (size.minDimension / 2f) - 3.dp.toPx() + rv * 15.dp.toPx()
                            drawCircle(
                                color = c.fg.copy(alpha = (1f - rv) * 0.42f),
                                radius = rr,
                                style = Stroke(width = (1.8f * (1f - rv) + 0.5f).dp.toPx()),
                            )
                        }
                    }
                    Box(
                        Modifier
                            .size(62.dp)
                            .graphicsLayer { scaleX = heroScale; scaleY = heroScale }
                            .clip(CircleShape)
                            .background(if (heroEnabled) c.fg else c.fg.copy(alpha = 0.14f))
                            .clickable(
                                interactionSource = heroInteraction,
                                indication = null,
                                enabled = heroEnabled,
                                role = Role.Button,
                                onClickLabel = heroDesc,
                                onClick = {
                                    when (heroMode) {
                                        "cancel" -> actions.onCancelSynthesis()
                                        "result" -> {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            actions.onToggleResultPlayback()
                                        }
                                        else -> {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            actions.onSynthesize()
                                        }
                                    }
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedContent(
                            targetState = heroMode to state.isResultPlaying,
                            transitionSpec = {
                                (scaleIn(MonoMotion.pressPop, initialScale = 0.62f) + fadeIn(MonoMotion.fast))
                                    .togetherWith(scaleOut(MonoMotion.fast, targetScale = 0.62f) + fadeOut(MonoMotion.fast))
                            },
                            label = "heroIcon",
                        ) { (m, playing) ->
                            val vec = when {
                                m == "cancel" -> MonoIcons.Stop
                                m == "result" && playing -> MonoIcons.Stop
                                m == "result" -> MonoIcons.Play
                                else -> MonoIcons.Wave
                            }
                            Icon(
                                imageVector = vec,
                                contentDescription = null,
                                tint = if (heroEnabled) c.bg else c.fgTertiary,
                                modifier = Modifier.size(MonoDimens.iconLarge),
                            )
                        }
                    }
                }

                DockCircleButton(
                    icon = MonoIcons.Refresh,
                    desc = "重新合成",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        actions.onSynthesize()
                    },
                    enabled = state.canSynthesize && !phase.isActive,
                    spinOnClick = true,
                    badge = textDirty,
                )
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
