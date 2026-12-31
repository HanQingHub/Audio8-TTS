@file:OptIn(ExperimentalFoundationApi::class)

package com.audio8.tts.ui.voices

import androidx.compose.animation.animateColorAsState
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
                        MonoTextButton("新建音色", onClick = onOpenClonePage)
                        MonoIconButton(
                            icon = MonoIcons.Settings,
                            contentDescription = "设置",
                            onClick = onOpenSettings,
                            tint = c.fgSecondary,
                            iconSize = 20.dp,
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
                                        .padding(horizontal = 20.dp)
                                        .padding(top = 20.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(model.shortName, style = MonoType.meta, color = c.fgSecondary)
                                    Spacer(Modifier.width(8.dp))
                                    Text("${list.size}", style = MonoType.monoSmall, color = c.fgTertiary)
                                    Spacer(Modifier.weight(1f))
                                    if (model == state.currentModel) {
                                        Text("当前模型", style = MonoType.meta, color = c.fgTertiary)
                                    }
                                }
                            }
                            items(list, key = { it.id }) { voice ->
                                val selected = state.selectedVoiceId == voice.id && voice.compatibleModel == state.currentModel
                                val playing = state.playback.isPlaying &&
                                    state.playback.target == PlaybackTarget.VOICE_REFERENCE &&
                                    state.playback.itemId == voice.id

                                val canPreview = !voice.audioPath.isNullOrBlank()
                                Column(Modifier.animateItem()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(if (selected) c.surface else androidx.compose.ui.graphics.Color.Transparent)
                                            .then(
                                                if (selected) Modifier.drawLeftSelectionBar(c.fg) else Modifier,
                                            )
                                            .heightIn(min = 70.dp)
                                            .monoPlainClickable(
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
                                            .padding(start = 20.dp, end = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                            Box(
                                                Modifier
                                                    .size(40.dp)
                                                    .borderCircle((if (playing || selected) c.fg else c.hairlineStrong).copy(alpha = if (canPreview) 1f else 0.3f))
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
                                                            playing -> "停止试听 ${voice.displayName}"
                                                            else -> "试听 ${voice.displayName}"
                                                        },
                                                        onClick = { if (canPreview) actions.onToggleVoicePreview(voice.id) },
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = if (playing) MonoIcons.Stop else MonoIcons.Play,
                                                    contentDescription = null,
                                                    tint = c.fg.copy(alpha = if (canPreview) 1f else 0.3f),
                                                    modifier = Modifier.size(if (playing) 12.dp else 16.dp),
                                                )
                                            }
                                        }

                                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                            Text(
                                                voice.displayName,
                                                style = MonoType.body,
                                                color = c.fg,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(3.dp))
                                            val meta = buildList {
                                                add(if (voice.origin == VoiceOrigin.DEFAULT) "默认" else "克隆")
                                                if (voice.durationMs > 0 && canPreview) add(UiFormat.durationSec(voice.durationMs))
                                                if (voice.compatibleModel != state.currentModel) add("需 ${voice.compatibleModel.shortName}")
                                            }.joinToString(" · ")
                                            Text(meta, style = MonoType.monoSmall, color = c.fgSecondary, maxLines = 1)
                                        }

                                        if (selected) {
                                            Icon(
                                                MonoIcons.Check,
                                                contentDescription = "当前音色",
                                                tint = c.fg,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }

                                        Box {
                                            MonoIconButton(
                                                icon = MonoIcons.More,
                                                contentDescription = "音色菜单 ${voice.displayName}",
                                                onClick = { menuVoiceId = voice.id },
                                                tint = c.fgSecondary,
                                                iconSize = 20.dp,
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
                                    MonoHairline(insetStart = 78.dp)
                                }
                            }
                        }
                        item(key = "bottomSpace") {
                            Spacer(Modifier.height(28.dp))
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

private fun Modifier.drawLeftSelectionBar(color: androidx.compose.ui.graphics.Color): Modifier =
    drawBehind {
        drawRect(color, topLeft = androidx.compose.ui.geometry.Offset.Zero, size = androidx.compose.ui.geometry.Size(2.dp.toPx(), size.height))
    }

private fun Modifier.borderCircle(color: androidx.compose.ui.graphics.Color): Modifier =
    drawBehind {
        val r = size.minDimension / 2f
        drawCircle(
            color = color,
            radius = r - 0.5.dp.toPx(),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()),
        )
    }

/**
 * Horizontal tone (音色风格) quick-pick strip. Lives on the voice library page so the library is
 * where you both choose a voice and shape its listening character; the selection is the same
 * `settings.tone` used by the Studio, so the two always agree.
 */
@Composable
private fun ToneStrip(
    selected: TonePreset,
    onSelect: (TonePreset) -> Unit,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "音色风格",
            style = MonoType.label,
            color = c.fgSecondary,
            maxLines = 1,
            modifier = Modifier.padding(start = 20.dp, end = 12.dp),
        )
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(end = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TonePreset.entries.forEach { tone ->
                val sel = tone == selected
                val shape = RoundedCornerShape(8.dp)
                val bg by animateColorAsState(if (sel) c.fg else Color.Transparent, MonoMotion.fastColor, label = "stripToneBg")
                val fg by animateColorAsState(if (sel) c.bg else c.fgSecondary, MonoMotion.fastColor, label = "stripToneFg")
                val borderColor by animateColorAsState(if (sel) c.fg else c.hairline, MonoMotion.fastColor, label = "stripToneBorder")
                Box(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(shape)
                        .background(bg)
                        .border(1.dp, borderColor, shape)
                        .monoPlainClickable(onClickLabel = "音色风格 ${tone.label}") {
                            if (!sel) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(tone)
                            }
                        }
                        .padding(horizontal = 13.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(tone.label, style = MonoType.label, color = fg, maxLines = 1, softWrap = false)
                }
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
