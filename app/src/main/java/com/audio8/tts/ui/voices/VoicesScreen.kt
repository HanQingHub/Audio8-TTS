@file:OptIn(ExperimentalFoundationApi::class)

package com.audio8.tts.ui.voices

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import com.audio8.tts.ui.components.monoClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.audio8.tts.audio.TonePreset
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.LightModelStatus
import com.audio8.tts.ui.ModelStoreState
import com.audio8.tts.ui.PlaybackTarget
import com.audio8.tts.ui.ThemeMode
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.VoiceOrigin
import com.audio8.tts.ui.VoiceProfile
import com.audio8.tts.ui.components.MonoConfirmDialog
import com.audio8.tts.ui.components.MonoDropdownMenu
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoIconButton
import com.audio8.tts.ui.components.MonoIcons
import com.audio8.tts.ui.components.MonoInfoSheet
import com.audio8.tts.ui.components.MonoTextButton
import com.audio8.tts.ui.components.MonoTopBar
import com.audio8.tts.ui.components.monoPlainClickable
import com.audio8.tts.ui.isModelInstalled
import com.audio8.tts.ui.selectedVoice
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoMotion
import com.audio8.tts.ui.theme.MonoTheme
import com.audio8.tts.ui.theme.MonoType
import com.audio8.tts.ui.theme.MonoWidthContainer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size

@Composable
fun VoicesScreen(
    state: Audio8UiState,
    actions: Audio8Actions,
    onOpenClonePage: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenModelsPage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    var menuVoiceId by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<VoiceProfile?>(null) }
    var viewingRef by remember { mutableStateOf<VoiceProfile?>(null) }
    var crossModelPrompt by remember { mutableStateOf<VoiceProfile?>(null) }

    val groupOrder = listOf(state.currentModel, if (state.currentModel == Audio8ModelId.PREVIEW_0_1B) Audio8ModelId.PREVIEW_0_6B else Audio8ModelId.PREVIEW_0_1B)
    val groups = groupOrder.map { model -> model to state.voices.filter { it.compatibleModel == model } }.filter { it.second.isNotEmpty() }

    Box(
        modifier = modifier.fillMaxSize().background(c.bg),
        contentAlignment = Alignment.TopCenter,
    ) {
        MonoWidthContainer {
            Column(Modifier.fillMaxSize()) {
                MonoTopBar(
                    title = "音色",
                    large = true,
                    actions = {
                        MonoIconButton(
                            icon = MonoIcons.Plus,
                            contentDescription = "新建音色",
                            onClick = onOpenClonePage,
                            tint = c.fg,
                        )
                        MonoIconButton(
                            icon = MonoIcons.Settings,
                            contentDescription = "设置",
                            onClick = onOpenSettings,
                            tint = c.fgSecondary,
                        )
                    },
                )
                ToneStrip(
                    selected = state.settings.tone,
                    onSelect = actions.onToneChange,
                )

                if (groups.isEmpty()) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text("暂无音色", style = MonoType.body, color = c.fgSecondary)
                    }
                } else {
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        groups.forEach { (model, list) ->
                            item(key = "header_${model.name}") {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = MonoDimens.pageHorizontal)
                                        .padding(top = MonoDimens.spaceL, bottom = MonoDimens.spaceS),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(model.shortName, style = MonoType.label, color = c.fgSecondary)
                                    Spacer(Modifier.width(MonoDimens.spaceS))
                                    Text("${list.size}", style = MonoType.monoSmall, color = c.fgTertiary)
                                    Spacer(Modifier.weight(1f))
                                    if (model == state.currentModel) {
                                        Box(
                                            Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(c.fg)
                                                .semantics { contentDescription = "当前模型" },
                                        )
                                    }
                                }
                            }
                            items(list, key = { it.id }) { voice ->
                                val selected = state.selectedVoiceId == voice.id && voice.compatibleModel == state.currentModel
                                val playing = state.playback.isPlaying &&
                                    state.playback.target == PlaybackTarget.VOICE_REFERENCE &&
                                    state.playback.itemId == voice.id

                                val canPreview = !voice.audioPath.isNullOrBlank()
                                val rowBg by animateColorAsState(if (selected) c.tonal else Color.Transparent, MonoMotion.fastColor, label = "voiceItemBg")
                                val rowShape = RoundedCornerShape(MonoDimens.radiusCard)
                                Column(Modifier.animateItem()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = MonoDimens.listRowInset, vertical = 2.dp)
                                            .clip(rowShape)
                                            .background(rowBg)
                                            .heightIn(min = MonoDimens.listRowHeight)
                                            .monoClickable(
                                                shape = rowShape,
                                                pressOverlay = false,
                                                scaleOnPress = 0.985f,
                                                onClickLabel = "选用 ${voice.displayName}",
                                                onClick = {
                                                    if (voice.compatibleModel == state.currentModel) {
                                                        actions.onSelectVoice(voice.id)
                                                    } else if (!state.isModelInstalled(voice.compatibleModel)) {
                                                        crossModelPrompt = voice
                                                    } else {
                                                        actions.onSelectModel(voice.compatibleModel)
                                                        if (!state.synthesis.phase.isActive) {
                                                            actions.onSelectVoice(voice.id)
                                                        }
                                                    }
                                                },
                                            )
                                            .padding(start = MonoDimens.listRowStart, end = MonoDimens.listRowEnd),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(Modifier.size(MonoDimens.iconButton), contentAlignment = Alignment.Center) {
                                            val playBg by animateColorAsState(if (playing) c.fg else c.tonal, MonoMotion.fastColor, label = "voicePlayBg")
                                            Box(
                                                Modifier
                                                    .size(40.dp)
                                                    .clip(CircleShape)
                                                    .background(if (canPreview) playBg else c.tonal)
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
                                                        onClick = { if (canPreview) actions.onToggleVoicePreview(voice.id) },
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                AnimatedContent(
                                                    targetState = playing,
                                                    transitionSpec = {
                                                        (fadeIn(MonoMotion.fast) + scaleIn(initialScale = 0.7f, animationSpec = MonoMotion.chipPop)) togetherWith
                                                            (fadeOut(MonoMotion.fast) + scaleOut(targetScale = 0.7f, animationSpec = MonoMotion.fast))
                                                    },
                                                    label = "voicePlayIcon",
                                                ) { isPlaying ->
                                                    Icon(
                                                        imageVector = if (isPlaying) MonoIcons.Stop else MonoIcons.Play,
                                                        contentDescription = null,
                                                        tint = if (isPlaying) c.bg else c.fg.copy(alpha = if (canPreview) 1f else 0.3f),
                                                        modifier = Modifier.size(MonoDimens.iconSmall),
                                                    )
                                                }
                                            }
                                            if (playing && state.playback.durationMs > 0L) {
                                                val ringP = (state.playback.positionMs.toFloat() / state.playback.durationMs).coerceIn(0f, 1f)
                                                Canvas(Modifier.size(46.dp)) {
                                                    val r = size.minDimension / 2f - 1.dp.toPx()
                                                    drawArc(
                                                        color = c.fg.copy(alpha = 0.55f),
                                                        startAngle = -90f,
                                                        sweepAngle = 360f * ringP,
                                                        useCenter = false,
                                                        topLeft = Offset(center.x - r, center.y - r),
                                                        size = Size(r * 2f, r * 2f),
                                                        style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round),
                                                    )
                                                }
                                            }
                                        }

                                        Column(Modifier.weight(1f).padding(start = MonoDimens.spaceM)) {
                                            Text(
                                                voice.displayName,
                                                style = MonoType.bodyMedium,
                                                color = c.fg,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            val meta = buildList {
                                                add(if (voice.origin == VoiceOrigin.DEFAULT) "默认" else "克隆")
                                                if (voice.durationMs > 0 && canPreview) add(UiFormat.durationSec(voice.durationMs))
                                            }.joinToString(" · ")
                                            Text(meta, style = MonoType.meta, color = c.fgSecondary, maxLines = 1)
                                        }

                                        if (selected) {
                                            Icon(
                                                MonoIcons.Check,
                                                contentDescription = "当前音色",
                                                tint = c.fg,
                                                modifier = Modifier.size(MonoDimens.icon),
                                            )
                                        }

                                        Box {
                                            MonoIconButton(
                                                icon = MonoIcons.More,
                                                contentDescription = "音色菜单 ${voice.displayName}",
                                                onClick = { menuVoiceId = voice.id },
                                                tint = c.fgSecondary,
                                            )
                                            MonoDropdownMenu(
                                                expanded = menuVoiceId == voice.id,
                                                onDismiss = { menuVoiceId = null },
                                                items = buildList {
                                                    add(Triple("查看参考文本", true) {
                                                        viewingRef = voice
                                                        menuVoiceId = null
                                                    })
                                                    if (voice.origin == VoiceOrigin.CLONED) {
                                                        add(Triple("删除音色", true) {
                                                            menuVoiceId = null
                                                            pendingDelete = voice
                                                        })
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        item(key = "bottomSpace") {
                            Spacer(Modifier.height(MonoDimens.spaceXL))
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { voice ->
        MonoConfirmDialog(
            title = "删除音色",
            message = "将删除「${voice.displayName}」及其参考音频，不可撤销。",
            confirmText = "删除",
            dismissText = "取消",
            destructive = true,
            onConfirm = {
                actions.onDeleteVoice(voice.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    viewingRef?.let { voice ->
        MonoInfoSheet(
            title = voice.displayName,
            body = voice.referenceText.ifBlank { "（无参考原文）" },
            onDismiss = { viewingRef = null },
            footnote = "${voice.compatibleModel.shortName} · ${if (voice.origin == VoiceOrigin.DEFAULT) "默认音色" else "克隆音色"}",
        )
    }

    crossModelPrompt?.let { voice ->
        MonoConfirmDialog(
            title = "使用 ${voice.compatibleModel.shortName} 音色",
            message = "「${voice.displayName}」绑定 ${voice.compatibleModel.shortName} 模型，需先下载 ${voice.compatibleModel.shortName}。",
            confirmText = "去下载",
            dismissText = "取消",
            onConfirm = {
                crossModelPrompt = null
                onOpenModelsPage()
            },
            onDismiss = { crossModelPrompt = null },
        )
    }
}

@Composable
private fun ToneStrip(
    selected: TonePreset,
    onSelect: (TonePreset) -> Unit,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = MonoDimens.pageHorizontal).padding(top = MonoDimens.spaceXS, bottom = MonoDimens.spaceM),
        horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TonePreset.entries.forEach { tone ->
            val sel = tone == selected
            val shape = CircleShape
            val bg by animateColorAsState(if (sel) c.fg else c.tonal, MonoMotion.fastColor, label = "stripToneBg")
            val fg by animateColorAsState(if (sel) c.bg else c.fg, MonoMotion.fastColor, label = "stripToneFg")
            val sc by animateFloatAsState(
                targetValue = if (sel) 1f else 0.95f,
                animationSpec = MonoMotion.chipPop,
                label = "stripToneScale",
            )
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = MonoDimens.controlCompact)
                    .graphicsLayer { scaleX = sc; scaleY = sc }
                    .clip(shape)
                    .background(bg)
                    .monoClickable(
                        shape = shape,
                        pressOverlay = false,
                        scaleOnPress = 0.93f,
                        onClickLabel = "音色风格 ${tone.label}",
                        onClick = {
                            if (!sel) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(tone)
                            }
                        },
                    )
                    .padding(horizontal = 4.dp, vertical = MonoDimens.spaceS),
                contentAlignment = Alignment.Center,
            ) {
                Text(tone.label, style = MonoType.label, color = fg, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Preview(name = "Voices Light", showBackground = true, widthDp = 393, heightDp = 852)
@Composable
private fun VoicesLightPreview() {
    MonoTheme(ThemeMode.LIGHT) {
        VoicesScreen(
            state = Audio8UiState(
                privacyAccepted = true,
                models = ModelStoreState(light = com.audio8.tts.ui.LightModelState(status = LightModelStatus.READY)),
                voices = listOf(
                    VoiceProfile("default-01b-reference", "元气火箭 · 默认女声", "今天天气不错。", Audio8ModelId.PREVIEW_0_1B, VoiceOrigin.DEFAULT, 5100),
                    VoiceProfile("c1", "我的声音", "这是一段克隆样本。", Audio8ModelId.PREVIEW_0_1B, VoiceOrigin.CLONED, 3200),
                ),
                selectedVoiceId = "default-01b-reference",
            ),
            actions = Audio8Actions(),
            onOpenClonePage = {},
            onOpenSettings = {},
            onOpenModelsPage = {},
        )
    }
}

@Preview(name = "Voices Dark Empty", showBackground = true, backgroundColor = 0xFF000000, widthDp = 393, heightDp = 852)
@Composable
private fun VoicesDarkEmptyPreview() {
    MonoTheme(ThemeMode.DARK) {
        VoicesScreen(
            state = Audio8UiState(privacyAccepted = true),
            actions = Audio8Actions(),
            onOpenClonePage = {},
            onOpenSettings = {},
            onOpenModelsPage = {},
        )
    }
}
