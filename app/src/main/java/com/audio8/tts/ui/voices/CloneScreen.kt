package com.audio8.tts.ui.voices

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.animateFloatAsState
import com.audio8.tts.ui.PlaybackTarget
import com.audio8.tts.ui.components.MonoActivityIndicator
import com.audio8.tts.ui.components.MonoIconButton
import com.audio8.tts.ui.components.QualityMeter
import com.audio8.tts.ui.components.monoClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.audio8.tts.ui.hasCloneAudio
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.audio8.tts.audio.ReferenceQuality
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.Audio8ModelSpecs
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.CloneAudio
import com.audio8.tts.ui.ThemeMode
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoIcons
import com.audio8.tts.ui.components.MonoLinearProgress
import com.audio8.tts.ui.components.MonoPrimaryButton
import com.audio8.tts.ui.components.MonoPulseDot
import com.audio8.tts.ui.components.MonoSecondaryButton
import com.audio8.tts.ui.components.MonoTextButton
import com.audio8.tts.ui.components.MonoTopBar
import com.audio8.tts.ui.components.MonoUnderlineField
import com.audio8.tts.ui.components.PreviewWaveform
import com.audio8.tts.ui.components.RecordingWaveform
import com.audio8.tts.ui.components.monoPlainClickable
import com.audio8.tts.ui.isCloneReferencePlaying
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoMotion
import com.audio8.tts.ui.theme.MonoTheme
import com.audio8.tts.ui.theme.MonoType
import java.io.File
import java.util.Locale
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding

/** Content fingerprint of a clone draft file, changes whenever draft WAV is replaced. */
fun cloneAudioStamp(audio: CloneAudio): String {
    val path = audio.path ?: return ""
    val lm = runCatching { File(path).lastModified() }.getOrDefault(0L)
    return "$path|$lm|${audio.durationMs}|${audio.sizeBytes}"
}

@Composable
fun CloneScreen(
    state: Audio8UiState,
    actions: Audio8Actions,
    onBack: () -> Unit,
    consumedAudioStamp: String?,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val clone = state.clone

    val currentStamp = cloneAudioStamp(clone.audio)
    val isConsumed = currentStamp.isNotEmpty() && currentStamp == consumedAudioStamp
    val hasUsableAudio = state.hasCloneAudio && !isConsumed

    var attemptedSave by rememberSaveable { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(clone.lastSavedVoiceId) {
        if (clone.lastSavedVoiceId != null) attemptedSave = false
    }

    val durationValid = clone.audio.durationMs in Audio8ModelSpecs.MIN_REFERENCE_MS..Audio8ModelSpecs.MAX_REFERENCE_MS
    val canSubmit = hasUsableAudio &&
        !clone.isRecording && !clone.isRequestingPermission && !clone.isImporting && !clone.isEncoding

    val handleBack = {
        if (clone.isRecording) actions.onStopRecording()
        onBack()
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
        Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().fillMaxSize()) {
            MonoTopBar(
                title = "新建音色",
                onBack = handleBack,
                actions = {
                    Box(
                        Modifier
                            .padding(end = MonoDimens.spaceM)
                            .clip(CircleShape)
                            .background(c.tonal)
                            .semantics { contentDescription = "绑定模型 ${state.currentModel.shortName}" }
                            .padding(horizontal = MonoDimens.spaceM, vertical = MonoDimens.spaceXS),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(state.currentModel.shortName, style = MonoType.label, color = c.fgSecondary, maxLines = 1)
                    }
                },
            )

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MonoDimens.pageHorizontal),
            ) {
                when {
                    clone.isRecording -> {
                        Column(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(10.dp), contentAlignment = Alignment.Center) {
                                MonoPulseDot(pulsing = true, color = c.fg, coreSize = 7.dp)
                            }
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = formatTenthsClock(clone.recordingElapsedMs),
                                style = MonoType.monoDisplay,
                                color = c.fg,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                            )
                            Spacer(Modifier.height(10.dp))
                            RecordingWaveform(level = clone.recordingLevel, active = true, modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(10.dp))
                            MonoLinearProgress(
                                progress = (clone.recordingElapsedMs.toFloat() / clone.maxRecordingMs.coerceAtLeast(1L)).coerceIn(0f, 1f),
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                                height = 3.dp,
                            )
                            Spacer(Modifier.height(26.dp))
                            val stopInteract = remember { MutableInteractionSource() }
                            val stopPressed by stopInteract.collectIsPressedAsState()
                            val stopScale by animateFloatAsState(
                                targetValue = if (stopPressed) 0.90f else 1f,
                                animationSpec = if (stopPressed) MonoMotion.pressIn else MonoMotion.pressPop,
                                label = "stopScale",
                            )
                            Box(
                                Modifier.size(88.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                val haloScale = 1f + (clone.recordingLevel.coerceIn(0f, 1f) * 0.24f)
                                Box(
                                    Modifier
                                        .size(78.dp)
                                        .graphicsLayer { scaleX = haloScale; scaleY = haloScale }
                                        .clip(CircleShape)
                                        .background(c.fg.copy(alpha = 0.08f)),
                                )
                                Box(
                                    Modifier
                                        .size(64.dp)
                                        .graphicsLayer { scaleX = stopScale; scaleY = stopScale }
                                        .clip(CircleShape)
                                        .background(c.fg)
                                        .semantics { contentDescription = "停止录音" }
                                        .clickable(
                                            interactionSource = stopInteract,
                                            indication = null,
                                            onClickLabel = "停止录音",
                                            onClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                actions.onStopRecording()
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(MonoIcons.Stop, contentDescription = null, tint = c.bg, modifier = Modifier.size(MonoDimens.iconLarge))
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                    }

                    !hasUsableAudio -> {
                        Column(Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    val recEnabled = !clone.isImporting && !clone.isRequestingPermission
                                    Box(
                                        Modifier
                                            .size(64.dp)
                                            .clip(CircleShape)
                                            .background(if (recEnabled) c.fg else c.fg.copy(alpha = 0.25f))
                                            .monoClickable(
                                                shape = CircleShape,
                                                pressOverlay = false,
                                                scaleOnPress = 0.91f,
                                                enabled = recEnabled,
                                                onClickLabel = "开始录音",
                                                onClick = {
                                                    attemptedSave = false
                                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    actions.onStartRecording()
                                                },
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(MonoIcons.Mic, contentDescription = null, tint = c.bg, modifier = Modifier.size(MonoDimens.iconLarge))
                                    }
                                    Spacer(Modifier.height(MonoDimens.spaceS))
                                    Text("录音", style = MonoType.meta, color = c.fgSecondary)
                                }

                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    val impEnabled = !clone.isRecording && !clone.isImporting
                                    Box(
                                        Modifier
                                            .size(64.dp)
                                            .clip(CircleShape)
                                            .background(c.tonal)
                                            .monoClickable(
                                                shape = CircleShape,
                                                pressOverlay = false,
                                                scaleOnPress = 0.91f,
                                                enabled = impEnabled,
                                                onClickLabel = "导入音频",
                                                onClick = {
                                                    attemptedSave = false
                                                    actions.onImportReferenceAudio()
                                                },
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (clone.isImporting) {
                                            MonoActivityIndicator(modifier = Modifier.size(MonoDimens.iconLarge), color = c.fg)
                                        } else {
                                            Icon(MonoIcons.Import, contentDescription = null, tint = c.fg, modifier = Modifier.size(MonoDimens.iconLarge))
                                        }
                                    }
                                    Spacer(Modifier.height(MonoDimens.spaceS))
                                    Text("导入", style = MonoType.meta, color = c.fgSecondary)
                                }
                            }

                            if (clone.permissionDenied) {
                                Spacer(Modifier.height(MonoDimens.spaceL))
                                Text("麦克风权限未开启", style = MonoType.label, color = c.danger)
                                Spacer(Modifier.height(MonoDimens.spaceS))
                                Row(horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceM)) {
                                    MonoSecondaryButton("重试", onClick = actions.onStartRecording)
                                    MonoSecondaryButton(
                                        "系统设置",
                                        onClick = {
                                            runCatching {
                                                val intent = Intent(
                                                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                    Uri.parse("package:${context.packageName}"),
                                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                context.startActivity(intent)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    hasUsableAudio -> {
                        Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                            val playing = state.isCloneReferencePlaying
                            val duration = state.playback.durationMs.takeIf { playing && it > 0 } ?: clone.audio.durationMs
                            val playBtnBg by androidx.compose.animation.animateColorAsState(if (playing) c.fg else c.tonal, MonoMotion.fastColor, label = "clonePlayBg")
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = MonoDimens.sheetRowHeight),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier
                                        .size(MonoDimens.touchMin)
                                        .clip(CircleShape)
                                        .background(playBtnBg)
                                        .semantics { contentDescription = if (playing) "停止试听参考音频" else "试听参考音频" }
                                        .monoClickable(shape = CircleShape, pressOverlay = false, scaleOnPress = 0.9f, onClickLabel = if (playing) "停止试听" else "试听参考音频", onClick = actions.onToggleClonePreview),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (playing) MonoIcons.Stop else MonoIcons.Play,
                                        contentDescription = null,
                                        tint = if (playing) c.bg else c.fg,
                                        modifier = Modifier.size(MonoDimens.icon),
                                    )
                                }
                                Spacer(Modifier.width(MonoDimens.spaceM))
                                Box(Modifier.weight(1f)) {
                                    PreviewWaveform(
                                        audioPath = clone.audio.path,
                                        isPlaying = playing,
                                        positionMs = if (playing) state.playback.positionMs else 0L,
                                        durationMs = duration,
                                        height = 56.dp,
                                        buckets = 52,
                                        onSeek = { f -> actions.onSeekPlayback(PlaybackTarget.CLONE_REFERENCE, f) },
                                    )
                                }
                                Spacer(Modifier.width(MonoDimens.spaceM))
                                Text(
                                    UiFormat.durationSec(duration),
                                    style = MonoType.monoSmall,
                                    color = c.fgSecondary,
                                    maxLines = 1,
                                )
                            }

                            Row(
                                Modifier.fillMaxWidth().padding(top = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = buildString {
                                        if (!clone.audio.isImported) append("录音 · ")
                                        append(clone.audio.displayName ?: "参考音频")
                                    },
                                    style = MonoType.monoSmall,
                                    color = c.fgSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                MonoIconButton(
                                    icon = MonoIcons.Mic,
                                    contentDescription = "重录",
                                    onClick = actions.onStartRecording,
                                    enabled = !clone.isImporting && !clone.isEncoding,
                                    size = MonoDimens.iconButtonSmall,
                                    iconSize = MonoDimens.iconSmall,
                                    tint = c.fgSecondary,
                                    filled = true,
                                )
                                Spacer(Modifier.width(MonoDimens.spaceS))
                                MonoIconButton(
                                    icon = MonoIcons.Import,
                                    contentDescription = "重新导入",
                                    onClick = actions.onImportReferenceAudio,
                                    enabled = !clone.isRecording && !clone.isImporting && !clone.isEncoding,
                                    size = MonoDimens.iconButtonSmall,
                                    iconSize = MonoDimens.iconSmall,
                                    tint = c.fgSecondary,
                                    filled = true,
                                )
                            }

                            val quality = clone.referenceQuality
                            AnimatedVisibility(
                                visible = quality != null,
                                enter = fadeIn(MonoMotion.enter) + expandVertically(MonoMotion.expandSize),
                                exit = fadeOut(MonoMotion.exit) + shrinkVertically(MonoMotion.expandSize),
                            ) {
                                val q = quality ?: return@AnimatedVisibility
                                val toneColor = when (q) {
                                    ReferenceQuality.GOOD -> c.fg
                                    ReferenceQuality.LOW -> c.fgSecondary
                                    else -> c.danger
                                }
                                Row(
                                    Modifier.fillMaxWidth().padding(top = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = q.label,
                                        style = MonoType.label,
                                        color = toneColor,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    QualityMeter(
                                        quality = q,
                                        modifier = Modifier.width(92.dp).height(18.dp),
                                    )
                                }
                            }

                            if (attemptedSave && !durationValid) {
                                Spacer(Modifier.height(8.dp))
                                Text("参考音频需 0.5–30 秒", style = MonoType.meta, color = c.danger)
                            }
                        }
                    }
                }

                if (clone.error != null && !clone.permissionDenied) {
                    Spacer(Modifier.height(8.dp))
                    Text(clone.error, style = MonoType.meta, color = c.danger, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }

                Spacer(Modifier.height(MonoDimens.spaceL))

                MonoUnderlineField(
                    value = clone.referenceText,
                    onValueChange = actions.onCloneTextChange,
                    placeholder = "这段音频里说的原话",
                    label = "参考原文",
                    minLines = 2,
                    maxLines = 5,
                    enabled = !clone.isEncoding,
                )
                if (attemptedSave && clone.referenceText.isBlank()) {
                    Text("请填写参考原文", style = MonoType.meta, color = c.danger, modifier = Modifier.padding(top = MonoDimens.spaceXS))
                }

                Spacer(Modifier.height(MonoDimens.spaceL))
                MonoUnderlineField(
                    value = clone.name,
                    onValueChange = actions.onCloneNameChange,
                    placeholder = "音色名称",
                    label = "音色名称",
                    singleLine = true,
                    maxLines = 1,
                    enabled = !clone.isEncoding,
                )
                if (attemptedSave && clone.name.isBlank()) {
                    Text("请填写音色名称", style = MonoType.meta, color = c.danger, modifier = Modifier.padding(top = MonoDimens.spaceXS))
                }

                Spacer(Modifier.height(MonoDimens.spaceXL))
            }

            Box(
                Modifier.fillMaxWidth().padding(horizontal = MonoDimens.pageHorizontal).padding(bottom = MonoDimens.spaceL, top = MonoDimens.spaceXS),
                contentAlignment = Alignment.Center,
            ) {
                MonoPrimaryButton(
                    text = if (clone.isEncoding) {
                        "${(clone.encodeProgress * 100).toInt().coerceIn(0, 100)}%"
                    } else "保存音色",
                    onClick = {
                        if (clone.referenceText.isBlank() || clone.name.isBlank() || !durationValid) {
                            attemptedSave = true
                        } else {
                            attemptedSave = false
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            actions.onSaveVoice()
                        }
                    },
                    modifier = Modifier.widthIn(min = 188.dp),
                    enabled = canSubmit,
                    progress = if (clone.isEncoding) clone.encodeProgress else null,
                )
            }
        }
    }
}

private fun formatTenthsClock(ms: Long): String {
    val tenths = (ms / 100L).coerceAtLeast(0L)
    val minutes = tenths / 600L
    val seconds = (tenths / 10L) % 60L
    val t = tenths % 10L
    return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, t)
}

@Preview(name = "Clone Dark Recording", showBackground = true, backgroundColor = 0xFF000000, widthDp = 393, heightDp = 852)
@Composable
private fun CloneRecordingPreview() {
    MonoTheme(ThemeMode.DARK) {
        CloneScreen(
            state = Audio8UiState(
                privacyAccepted = true,
                clone = com.audio8.tts.ui.CloneState(isRecording = true, recordingElapsedMs = 6400L, recordingLevel = 0.5f),
            ),
            actions = Audio8Actions(),
            onBack = {},
            consumedAudioStamp = null,
        )
    }
}
