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
                    Row(
                        Modifier.heightIn(min = 48.dp).padding(start = 4.dp, end = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "绑定 ${state.currentModel.shortName}",
                            style = MonoType.monoSmall,
                            color = c.fgSecondary,
                            maxLines = 1,
                        )
                    }
                },
            )

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                when {
                    clone.isRecording -> {
                        Column(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MonoPulseDot(pulsing = true, color = c.fg, coreSize = 8.dp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = formatTenthsClock(clone.recordingElapsedMs),
                                    style = MonoType.monoDisplay.copy(fontSize = androidx.compose.ui.unit.TextUnit(38f, androidx.compose.ui.unit.TextUnitType.Sp)),
                                    color = c.fg,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                )
                                // Balances the pulse dot on the left so the clock stays optically centred.
                                Spacer(Modifier.width(25.dp))
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "${(clone.recordingElapsedMs / 1000f).let { String.format(Locale.US, "%.1f", it) }} / 30 s",
                                style = MonoType.monoSmall,
                                color = c.fgSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(14.dp))
                            RecordingWaveform(level = clone.recordingLevel, active = true, modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(6.dp))
                            MonoLinearProgress(
                                progress = (clone.recordingElapsedMs.toFloat() / clone.maxRecordingMs.coerceAtLeast(1L)).coerceIn(0f, 1f),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(18.dp))
                            MonoPrimaryButton(
                                text = "停止录音",
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    actions.onStopRecording()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    !hasUsableAudio -> {
                        Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                MonoPrimaryButton(
                                    text = if (clone.isRequestingPermission) "准备中" else "录音",
                                    onClick = {
                                        attemptedSave = false
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        actions.onStartRecording()
                                    },
                                    modifier = Modifier.weight(1f),
                                    enabled = !clone.isImporting && !clone.isRequestingPermission,
                                )
                                MonoSecondaryButton(
                                    text = "导入音频",
                                    onClick = {
                                        attemptedSave = false
                                        actions.onImportReferenceAudio()
                                    },
                                    modifier = Modifier.weight(1f),
                                    enabled = !clone.isRecording && !clone.isImporting,
                                    loading = clone.isImporting,
                                )
                            }

                            if (clone.permissionDenied) {
                                Spacer(Modifier.height(14.dp))
                                Text(
                                    "麦克风权限未开启",
                                    style = MonoType.body.copy(fontSize = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp)),
                                    color = c.danger,
                                )
                                Row(Modifier.padding(top = 2.dp)) {
                                    MonoTextButton("重试", onClick = actions.onStartRecording)
                                    MonoTextButton(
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
                                        color = c.fgSecondary,
                                    )
                                }
                            }
                        }
                    }

                    hasUsableAudio -> {
                        Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                            val playing = state.isCloneReferencePlaying
                            val duration = state.playback.durationMs.takeIf { playing && it > 0 }
                                ?: clone.audio.durationMs
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp)
                                    .border(1.dp, c.hairline, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier
                                        .size(44.dp)
                                        .semantics { contentDescription = if (playing) "停止试听参考音频" else "试听参考音频" }
                                        .clip(CircleShape)
                                        .monoPlainClickable(
                                            onClickLabel = if (playing) "停止试听" else "试听参考音频",
                                            onClick = actions.onToggleClonePreview,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (playing) MonoIcons.Stop else com.audio8.tts.ui.components.MonoIcons.Play,
                                        contentDescription = null,
                                        tint = c.fg,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Box(Modifier.weight(1f)) {
                                    PreviewWaveform(
                                        audioPath = clone.audio.path,
                                        isPlaying = playing,
                                        positionMs = if (playing) state.playback.positionMs else 0L,
                                        durationMs = duration,
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    UiFormat.durationSec(duration),
                                    style = MonoType.monoSmall,
                                    color = c.fgSecondary,
                                    maxLines = 1,
                                )
                                Spacer(Modifier.width(4.dp))
                            }

                            Row(
                                Modifier.fillMaxWidth().padding(top = 4.dp),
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
                                MonoTextButton(
                                    "重录",
                                    onClick = actions.onStartRecording,
                                    enabled = !clone.isImporting && !clone.isEncoding,
                                    color = c.fgSecondary,
                                )
                                MonoTextButton(
                                    "重新导入",
                                    onClick = actions.onImportReferenceAudio,
                                    enabled = !clone.isRecording && !clone.isImporting && !clone.isEncoding,
                                    color = c.fgSecondary,
                                )
                            }

                            // Reference quality verdict from the raw capture (before conditioning).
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
                                    Modifier.fillMaxWidth().padding(top = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.size(6.dp).clip(CircleShape).background(toneColor))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = q.label,
                                        style = MonoType.meta.copy(fontWeight = FontWeight.Medium),
                                        color = toneColor,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = q.advice,
                                        style = MonoType.meta,
                                        color = c.fgSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            if (attemptedSave && !durationValid) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "参考音频需 0.5–30 秒",
                                    style = MonoType.meta,
                                    color = c.danger,
                                )
                            }
                        }
                    }
                }

                if (clone.error != null && !clone.permissionDenied) {
                    Spacer(Modifier.height(8.dp))
                    Text(clone.error, style = MonoType.meta, color = c.danger, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }

                MonoHairline(Modifier.padding(top = 14.dp))
                Spacer(Modifier.height(6.dp))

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
                    Text("请填写参考原文", style = MonoType.meta, color = c.danger, modifier = Modifier.padding(top = 4.dp))
                }

                Spacer(Modifier.height(16.dp))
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
                    Text("请填写音色名称", style = MonoType.meta, color = c.danger, modifier = Modifier.padding(top = 4.dp))
                }

                Spacer(Modifier.height(24.dp))
            }

            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
                MonoPrimaryButton(
                    text = if (clone.isEncoding) {
                        "编码中 ${(clone.encodeProgress * 100).toInt().coerceIn(0, 100)}%"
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
                    modifier = Modifier.fillMaxWidth(),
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
