@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package com.audio8.tts.ui.studio

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audio8.tts.audio.TonePreset
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8Language
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.LightModelStatus
import com.audio8.tts.ui.PlaybackTarget
import com.audio8.tts.ui.QualityModelStatus
import com.audio8.tts.ui.SynthesisPhase
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.VoiceOrigin
import com.audio8.tts.ui.VoiceProfile
import com.audio8.tts.ui.canSynthesize
import com.audio8.tts.ui.components.MonoFactRow
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoIconButton
import com.audio8.tts.ui.components.MonoIcons
import com.audio8.tts.ui.components.MonoLinearProgress
import com.audio8.tts.ui.components.MonoNumericControlRow
import com.audio8.tts.ui.components.MonoPrimaryButton
import com.audio8.tts.ui.components.MonoSecondaryButton
import com.audio8.tts.ui.components.MonoSettingRow
import com.audio8.tts.ui.components.MonoSheet
import com.audio8.tts.ui.components.MonoSwitch
import com.audio8.tts.ui.components.MonoTextButton
import com.audio8.tts.ui.components.monoPlainClickable
import com.audio8.tts.ui.isModelInstalled
import com.audio8.tts.ui.isModelReady
import com.audio8.tts.ui.selectedVoice
import com.audio8.tts.ui.theme.LocalAnimationsEnabled
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoMotion
import com.audio8.tts.ui.theme.MonoType
import java.io.File
import java.util.Locale
import com.audio8.tts.ui.Audio8ModelSpecs

@Composable
fun StudioModelSheet(
    state: Audio8UiState,
    actions: Audio8Actions,
    onDismiss: () -> Unit,
    onOpenModelManager: () -> Unit,
) {
    val c = LocalMonoColors.current
    MonoSheet(title = "选择模型", onDismiss = onDismiss) {
        // 0.1B block
        val light = state.models.light
        val lightReady = light.status == LightModelStatus.READY
        val lProgress = if (light.totalBytes > 0) (light.downloadedBytes.toFloat() / light.totalBytes).coerceIn(0f, 1f) else 0f
        ModelSheetBlock(
            title = "0.1B",
            subtitle = "INT8 · ${Audio8ModelSpecs.LIGHT_PACKAGE_LABEL}",
            statusText = when {
                light.loaded -> "已载入"
                light.status == LightModelStatus.READY -> "已安装"
                light.status == LightModelStatus.DOWNLOADING -> "下载中 ${(lProgress * 100).toInt()}%"
                light.status == LightModelStatus.PAUSED -> "已暂停"
                light.status == LightModelStatus.VERIFYING -> "校验中"
                light.status == LightModelStatus.LOADING -> "载入中"
                light.status == LightModelStatus.FAILED -> "下载失败"
                light.status == LightModelStatus.NOT_DOWNLOADED -> "未下载"
                else -> "未就绪"
            },
            selected = state.currentModel == Audio8ModelId.PREVIEW_0_1B,
            progress = when (light.status) {
                LightModelStatus.DOWNLOADING, LightModelStatus.PAUSED -> lProgress
                else -> null
            },
            progressIndeterminate = light.status == LightModelStatus.VERIFYING,
            onClick = {
                if (lightReady) {
                    if (state.currentModel != Audio8ModelId.PREVIEW_0_1B) actions.onSelectModel(Audio8ModelId.PREVIEW_0_1B)
                    onDismiss()
                }
            },
        ) {
            when (light.status) {
                LightModelStatus.READY -> if (state.currentModel != Audio8ModelId.PREVIEW_0_1B) {
                    MonoSecondaryButton("切换", onClick = {
                        actions.onSelectModel(Audio8ModelId.PREVIEW_0_1B)
                        onDismiss()
                    }, minHeight = 40.dp)
                }
                LightModelStatus.DOWNLOADING -> MonoSecondaryButton("暂停", onClick = actions.onPauseLightDownload, minHeight = 40.dp)
                LightModelStatus.PAUSED -> MonoPrimaryButton("继续", onClick = actions.onResumeLightDownload, minHeight = 40.dp)
                LightModelStatus.FAILED -> MonoTextButton("重试", onClick = actions.onRetryLight)
                LightModelStatus.NOT_DOWNLOADED -> MonoPrimaryButton("下载", onClick = actions.onDownloadLight, minHeight = 40.dp)
                else -> Unit
            }
        }

        if (light.status == LightModelStatus.DOWNLOADING || light.status == LightModelStatus.PAUSED) {
            val meta = buildList {
                if (light.status == LightModelStatus.DOWNLOADING && light.speedBytesPerSec > 0) {
                    add(UiFormat.speed(light.speedBytesPerSec))
                }
                if (light.etaSeconds != null && light.status == LightModelStatus.DOWNLOADING) {
                    add("剩余 ${UiFormat.eta(light.etaSeconds)}")
                }
                light.currentSource?.let { add(it) }
                light.pauseReason?.let { add(it) }
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(meta, style = MonoType.monoSmall, color = c.fgSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        if (light.status == LightModelStatus.FAILED && light.error != null) {
            Spacer(Modifier.height(8.dp))
            Text(light.error, style = MonoType.meta, color = c.danger, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        MonoHairline()
        Spacer(Modifier.height(14.dp))

        // 0.6B block
        val quality = state.models.quality
        val qProgress = if (quality.totalBytes > 0) (quality.downloadedBytes.toFloat() / quality.totalBytes).coerceIn(0f, 1f) else 0f
        ModelSheetBlock(
            title = "0.6B",
            subtitle = "INT4 · ${Audio8ModelSpecs.QUALITY_PACKAGE_LABEL}",
            statusText = when (quality.status) {
                QualityModelStatus.INSTALLED -> if (quality.loaded) "已载入" else "已安装"
                QualityModelStatus.LOADING -> "载入中"
                QualityModelStatus.DOWNLOADING -> "下载中 ${(qProgress * 100).toInt()}%"
                QualityModelStatus.PAUSED -> "已暂停"
                QualityModelStatus.VERIFYING -> "校验中"
                QualityModelStatus.FAILED -> "下载失败"
                QualityModelStatus.NOT_DOWNLOADED -> "未下载"
            },
            selected = state.currentModel == Audio8ModelId.PREVIEW_0_6B,
            progress = when (quality.status) {
                QualityModelStatus.DOWNLOADING, QualityModelStatus.PAUSED -> qProgress
                QualityModelStatus.VERIFYING -> null
                else -> null
            },
            progressIndeterminate = quality.status == QualityModelStatus.VERIFYING,
            onClick = {
                if (quality.status == QualityModelStatus.INSTALLED) {
                    if (state.currentModel != Audio8ModelId.PREVIEW_0_6B) actions.onSelectModel(Audio8ModelId.PREVIEW_0_6B)
                    onDismiss()
                }
            },
        ) {
            when (quality.status) {
                QualityModelStatus.INSTALLED -> if (state.currentModel != Audio8ModelId.PREVIEW_0_6B) {
                    MonoSecondaryButton("切换", onClick = {
                        actions.onSelectModel(Audio8ModelId.PREVIEW_0_6B)
                        onDismiss()
                    }, minHeight = 40.dp)
                }
                QualityModelStatus.DOWNLOADING -> MonoSecondaryButton("暂停", onClick = actions.onPauseDownload, minHeight = 40.dp)
                QualityModelStatus.PAUSED -> MonoPrimaryButton("继续", onClick = actions.onResumeDownload, minHeight = 40.dp)
                QualityModelStatus.FAILED -> MonoSecondaryButton("重试", onClick = actions.onRetryQuality, minHeight = 40.dp)
                QualityModelStatus.NOT_DOWNLOADED -> MonoPrimaryButton("下载", onClick = actions.onDownloadQuality, minHeight = 40.dp)
                else -> Unit
            }
        }

        if (quality.status == QualityModelStatus.DOWNLOADING || quality.status == QualityModelStatus.PAUSED) {
            val meta = buildList {
                if (quality.status == QualityModelStatus.DOWNLOADING && quality.speedBytesPerSec > 0) {
                    add(UiFormat.speed(quality.speedBytesPerSec))
                }
                if (quality.etaSeconds != null && quality.status == QualityModelStatus.DOWNLOADING) {
                    add("剩余 ${UiFormat.eta(quality.etaSeconds)}")
                }
                quality.currentSource?.let { add(it) }
                quality.pauseReason?.let { add(it) }
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(meta, style = MonoType.monoSmall, color = c.fgSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        if (quality.status == QualityModelStatus.FAILED && quality.error != null) {
            Spacer(Modifier.height(8.dp))
            Text(quality.error, style = MonoType.meta, color = c.danger, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }

        Spacer(Modifier.height(12.dp))
        MonoHairline()
        MonoSettingRow(
            label = "模型与存储管理",
            onClick = {
                onDismiss()
                onOpenModelManager()
            },
            showChevron = true,
            hairline = false,
        )
    }
}

@Composable
private fun ModelSheetBlock(
    title: String,
    subtitle: String,
    statusText: String,
    selected: Boolean,
    progress: Float?,
    progressIndeterminate: Boolean = false,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val c = LocalMonoColors.current
    Row(
        Modifier.fillMaxWidth().monoPlainClickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MonoType.bodyMedium, color = c.fg, maxLines = 1)
                Spacer(Modifier.width(10.dp))
                Text(subtitle, style = MonoType.meta, color = c.fgSecondary, maxLines = 1)
            }
            Spacer(Modifier.height(4.dp))
            Text(statusText, style = MonoType.monoSmall, color = if (selected) c.fg else c.fgSecondary, maxLines = 1)
            if (progress != null || progressIndeterminate) {
                Spacer(Modifier.height(8.dp))
                MonoLinearProgress(progress = progress, modifier = Modifier.fillMaxWidth(), color = c.fg)
            }
        }
        Spacer(Modifier.width(12.dp))
        if (selected) {
            Icon(MonoIcons.Check, contentDescription = "当前模型", tint = c.fg, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(4.dp))
        }
        trailing()
    }
}

@Composable
fun StudioVoiceSheet(
    state: Audio8UiState,
    actions: Audio8Actions,
    onDismiss: () -> Unit,
    onOpenClone: () -> Unit,
    onOpenModels: () -> Unit,
) {
    val c = LocalMonoColors.current
    val groups = listOf(state.currentModel, state.currentModel.otherModel())
    MonoSheet(title = "选择音色", onDismiss = onDismiss) {
        groups.forEach { model ->
            val list = state.voices.filter { it.compatibleModel == model }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    model.shortName,
                    style = MonoType.meta.copy(fontWeight = FontWeight.Medium),
                    color = c.fgSecondary,
                )
                Spacer(Modifier.width(8.dp))
                Text("${list.size}", style = MonoType.monoSmall, color = c.fgTertiary)
            }
            if (list.isEmpty()) {
                Row(
                    Modifier.fillMaxWidth().height(44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            model == Audio8ModelId.PREVIEW_0_6B && !state.isModelInstalled(model) -> "未下载，下载后需新建音色"
                            model == Audio8ModelId.PREVIEW_0_6B -> "无内置音色，需新建音色"
                            else -> "暂无音色"
                        },
                        style = MonoType.meta,
                        color = c.fgTertiary,
                        modifier = Modifier.weight(1f),
                    )
                    if (model == Audio8ModelId.PREVIEW_0_6B && !state.isModelInstalled(model)) {
                        MonoTextButton("下载模型", onClick = {
                            onDismiss()
                            onOpenModels()
                        }, color = c.fgSecondary)
                    } else if (model == Audio8ModelId.PREVIEW_0_6B) {
                        MonoTextButton("新建音色", onClick = {
                            onDismiss()
                            onOpenClone()
                        }, color = c.fgSecondary)
                    }
                }
            } else {
                list.forEach { voice ->
                    StudioVoiceSheetRow(
                        voice = voice,
                        selected = state.selectedVoiceId == voice.id && voice.compatibleModel == state.currentModel,
                        playing = state.playback.isPlaying &&
                            state.playback.target == PlaybackTarget.VOICE_REFERENCE &&
                            state.playback.itemId == voice.id,
                        compatibleNow = voice.compatibleModel == state.currentModel,
                        onSelect = {
                            val wasCompatible = voice.compatibleModel == state.currentModel
                            if (!wasCompatible) actions.onSelectModel(voice.compatibleModel)
                            actions.onSelectVoice(voice.id)
                            onDismiss()
                        },
                        onPreview = { actions.onToggleVoicePreview(voice.id) },
                    )
                    MonoHairline()
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        MonoSecondaryButton(
            text = "新建音色",
            onClick = {
                onDismiss()
                onOpenClone()
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
    }
}

private fun Audio8ModelId.otherModel(): Audio8ModelId =
    if (this == Audio8ModelId.PREVIEW_0_1B) Audio8ModelId.PREVIEW_0_6B else Audio8ModelId.PREVIEW_0_1B

@Composable
internal fun StudioVoiceSheetRow(
    voice: VoiceProfile,
    selected: Boolean,
    playing: Boolean,
    compatibleNow: Boolean,
    onSelect: () -> Unit,
    onPreview: () -> Unit,
) {
    val c = LocalMonoColors.current
    val canPreview = !voice.audioPath.isNullOrBlank()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .monoPlainClickable(onClick = onSelect)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(38.dp)
                    .border(1.dp, (if (playing || selected) c.fg else c.hairlineStrong).copy(alpha = if (canPreview) 1f else 0.3f), CircleShape)
                    .clip(CircleShape)
                    .semantics {
                        contentDescription = when {
                            !canPreview -> "无参考音频，不可试听 ${voice.displayName}"
                            playing -> "停止试听 ${voice.displayName}"
                            else -> "试听 ${voice.displayName}"
                        }
                    }
                    .monoPlainClickable(
                        enabled = canPreview,
                        onClickLabel = when {
                            !canPreview -> "无参考音频，不可试听"
                            playing -> "停止试听"
                            else -> "试听参考音频"
                        },
                        onClick = { if (canPreview) onPreview() },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (playing) MonoIcons.Stop else MonoIcons.Play,
                    contentDescription = null,
                    tint = c.fg.copy(alpha = if (canPreview) 1f else 0.3f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(voice.displayName, style = MonoType.body, color = c.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = buildList {
                if (voice.origin == VoiceOrigin.DEFAULT) add("默认")
                if (voice.durationMs > 0 && canPreview) add(UiFormat.durationSec(voice.durationMs))
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(meta, style = MonoType.monoSmall, color = c.fgSecondary, maxLines = 1)
            }
        }
        if (!compatibleNow) {
            Text("跨模型", style = MonoType.meta, color = c.fgTertiary, maxLines = 1)
            Spacer(Modifier.width(8.dp))
        }
        if (selected) {
            Icon(MonoIcons.Check, contentDescription = "当前音色", tint = c.fg, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
        }
    }
}

@Composable
fun StudioSoundSheet(
    state: Audio8UiState,
    actions: Audio8Actions,
    onDismiss: () -> Unit,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    val s = state.settings
    MonoSheet(title = "声音调节", onDismiss = onDismiss) {
        TonePicker(selected = s.tone, onSelect = actions.onToneChange)
        Spacer(Modifier.height(14.dp))
        MonoHairline()
        MonoNumericControlRow(
            label = "语速",
            valueText = String.format(Locale.US, "%.2f×", s.speechRate),
            value = s.speechRate,
            valueRange = 0.5f..2.0f,
            step = 0.05f,
            decimals = 2,
            onValueChange = actions.onSpeechRateChange,
        )
        MonoHairline()
        MonoNumericControlRow(
            label = "音高",
            valueText = when {
                s.pitchSemitones > 0.01f -> "+${s.pitchSemitones.toInt()}"
                s.pitchSemitones < -0.01f -> "${s.pitchSemitones.toInt()}"
                else -> "0"
            },
            value = s.pitchSemitones,
            valueRange = -12f..12f,
            step = 1f,
            decimals = 0,
            onValueChange = actions.onPitchSemitonesChange,
        )
        MonoHairline()

        Spacer(Modifier.height(18.dp))
        Text("结果标注语言", style = MonoType.label, color = c.fgSecondary, modifier = Modifier.padding(bottom = 8.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Audio8Language.entries.forEach { lang ->
                val selected = state.synthesis.language == lang
                val shape = RoundedCornerShape(8.dp)
                Box(
                    Modifier
                        .heightIn(min = 46.dp)
                        .clip(shape)
                        .background(if (selected) c.fg else Color.Transparent)
                        .then(if (!selected) Modifier.border(1.dp, c.hairline, shape) else Modifier)
                        .monoPlainClickable(
                            onClickLabel = "标注语言 ${lang.label}",
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                actions.onLanguageChange(lang)
                            },
                        )
                        .padding(horizontal = 15.dp, vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = lang.label,
                        style = MonoType.label,
                        color = if (selected) c.bg else c.fgSecondary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        MonoSettingRow(
            label = "流式输出",
            hairline = false,
            trailing = {
                MonoSwitch(
                    checked = s.streaming,
                    onCheckedChange = actions.onStreamingChange,
                    contentDescription = "流式输出",
                )
            },
        )

        if (s.speechRate != 1f || s.pitchSemitones != 0f) {
            Text(
                "语速与音高在合成完成后应用于回放与导出",
                style = MonoType.meta,
                color = c.fgSecondary,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
        }
    }
}

/**
 * Tone (听感) picker: five chips plus a monochrome "listening curve" that morphs between tones.
 * The curve is a qualitative profile of each preset across five bands (low → air), matching the
 * intent of the core [TonePreset] equaliser; bars spring to their new profile when the tone changes.
 */
@Composable
private fun TonePicker(
    selected: TonePreset,
    onSelect: (TonePreset) -> Unit,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    Text("音色风格", style = MonoType.label, color = c.fgSecondary, modifier = Modifier.padding(bottom = 8.dp))
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TonePreset.entries.forEach { tone ->
            ToneChip(
                tone = tone,
                selected = tone == selected,
                onClick = {
                    if (tone != selected) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(tone)
                    }
                },
            )
        }
    }
    Spacer(Modifier.height(14.dp))
    ToneCurveBars(tone = selected, modifier = Modifier.fillMaxWidth().height(46.dp))
    Spacer(Modifier.height(8.dp))
    // Cross-fade the one-line character hint so switching tones feels like a morph, not a swap.
    androidx.compose.animation.AnimatedContent(
        targetState = selected,
        transitionSpec = {
            (androidx.compose.animation.fadeIn(MonoMotion.enter) + androidx.compose.animation.slideInVertically(MonoMotion.enterOffset) { it / 3 }) togetherWith
                (androidx.compose.animation.fadeOut(MonoMotion.exit) + androidx.compose.animation.slideOutVertically(MonoMotion.exitOffset) { -it / 3 })
        },
        label = "toneHint",
    ) { tone ->
        Text(tone.hint, style = MonoType.meta, color = c.fgSecondary, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun ToneChip(
    tone: TonePreset,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalMonoColors.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val shape = RoundedCornerShape(8.dp)
    val bg by animateColorAsState(if (selected) c.fg else Color.Transparent, MonoMotion.fastColor, label = "toneChipBg")
    val borderColor by animateColorAsState(if (selected) c.fg else c.hairline, MonoMotion.fastColor, label = "toneChipBorder")
    val contentColor by animateColorAsState(if (selected) c.bg else c.fgSecondary, MonoMotion.fastColor, label = "toneChipFg")
    val scale by animateFloatAsState(
        targetValue = if (selected) 1f else 0.94f,
        animationSpec = if (animationsEnabled) MonoMotion.chipPop else MonoMotion.fast,
        label = "toneChipScale",
    )
    Box(
        Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .heightIn(min = 46.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, borderColor, shape)
            .monoPlainClickable(onClickLabel = "音色风格 ${tone.label}", onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = tone.label,
            style = MonoType.label,
            color = contentColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun toneProfile(tone: TonePreset): FloatArray = when (tone) {
    TonePreset.NATURAL -> floatArrayOf(0.42f, 0.42f, 0.42f, 0.42f, 0.42f)
    TonePreset.WARM -> floatArrayOf(0.92f, 0.80f, 0.54f, 0.38f, 0.28f)
    TonePreset.CLEAR -> floatArrayOf(0.34f, 0.40f, 0.58f, 0.84f, 0.62f)
    TonePreset.DEEP -> floatArrayOf(1.00f, 0.86f, 0.52f, 0.32f, 0.22f)
    TonePreset.BRIGHT -> floatArrayOf(0.30f, 0.36f, 0.52f, 0.74f, 0.96f)
}

@Composable
private fun ToneCurveBars(
    tone: TonePreset,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val profile = toneProfile(tone)
    // One spring per band so all five bands travel and settle together, slightly over-damped.
    val bands = (0 until 5).map { b ->
        animateFloatAsState(
            targetValue = profile[b],
            animationSpec = if (animationsEnabled) MonoMotion.settle else MonoMotion.fast,
            label = "toneBand$b",
        )
    }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val perBand = 5
        val total = perBand * 5
        val gap = w / total
        val barW = (gap * 0.46f).coerceIn(2.dp.toPx(), 5.dp.toPx())
        val baseY = h - 1.dp.toPx()
        val shape = floatArrayOf(0.70f, 0.90f, 1.00f, 0.90f, 0.70f)
        // Base hairline (0 level).
        drawLine(c.hairline, Offset(0f, baseY), Offset(w, baseY), strokeWidth = 1f)
        for (i in 0 until total) {
            val band = i / perBand
            val within = i % perBand
            // Normalise every band to the same peak so the silhouette reads as one smooth curve.
            val level = bands[band].value / 1.00f
            val v = (level * shape[within]).coerceIn(0f, 1f)
            val bh = (v * (h - 4.dp.toPx())).coerceAtLeast(2.dp.toPx())
            val x = i * gap + (gap - barW) / 2f
            drawRoundRect(
                color = c.fg.copy(alpha = 0.32f + 0.68f * v),
                topLeft = Offset(x, baseY - bh),
                size = Size(barW, bh),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

@Composable
fun StudioResultDetailsSheet(
    state: Audio8UiState,
    actions: Audio8Actions,
    onDismiss: () -> Unit,
) {
    val c = LocalMonoColors.current
    val syn = state.synthesis
    val result = syn.result
    val isError = syn.phase == SynthesisPhase.ERROR
    MonoSheet(title = if (isError) "错误详情" else "合成详情", onDismiss = onDismiss) {
        if (isError) {
            SelectionContainer {
                Text(
                    text = syn.error ?: "合成失败",
                    style = MonoType.body,
                    color = c.danger,
                )
            }
            syn.statusMessage?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, style = MonoType.meta, color = c.fgSecondary)
            }
            if (state.canSynthesize) {
                Spacer(Modifier.height(20.dp))
                MonoPrimaryButton("重试合成", onClick = {
                    onDismiss()
                    actions.onSynthesize()
                }, modifier = Modifier.fillMaxWidth())
            }
            return@MonoSheet
        }

        if (result != null) {
            SelectionContainer {
                Text(result.text, style = MonoType.body, color = c.fg)
            }
            Spacer(Modifier.height(16.dp))
            MonoHairline()
            val m = result.metrics
            val quant = result.quantization.ifBlank { result.model.quantization }
            MonoFactRow("模型与精度", "${result.model.shortName} · $quant")
            MonoFactRow("音色", result.voiceName, monoValue = false)
            result.language?.let { MonoFactRow("标注语言", it.label, monoValue = false) }
            MonoFactRow("时长", UiFormat.durationSec(result.durationMs, 2))
            MonoFactRow(
                "采样率",
                String.format(Locale.US, "%.1f kHz · %s", result.sampleRate / 1000.0, if (result.channels == 1) "单声道" else "${result.channels} 声道"),
            )
            MonoFactRow("总耗时", UiFormat.millis(m.totalMs))
            MonoFactRow("首包延迟", UiFormat.millis(m.firstAudioMs))
            MonoFactRow("引擎载入", UiFormat.millis(m.loadMs))
            MonoFactRow("冷启动", UiFormat.millis(m.coldStartMs))
            MonoFactRow("RTF", UiFormat.rtf(m.rtf))
            MonoFactRow("生成帧数", if (m.framesGenerated > 0) "${m.framesGenerated}" else "—")
            MonoFactRow("峰值内存", UiFormat.bytes(m.peakMemoryBytes))
            MonoFactRow("流式输出", if (result.streaming) "开启" else "关闭")
            MonoFactRow(
                "文件大小",
                runCatching { File(result.audioPath).takeIf { it.isFile }?.length() }.getOrNull()?.let { UiFormat.bytes(it) } ?: "—",
                hairline = false,
            )
        } else {
            Text("暂无可查看的结果", style = MonoType.body, color = c.fgSecondary)
        }
    }
}
