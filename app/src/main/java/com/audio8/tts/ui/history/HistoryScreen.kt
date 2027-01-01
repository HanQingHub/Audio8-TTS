@file:OptIn(ExperimentalFoundationApi::class)

package com.audio8.tts.ui.history

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.audio8.tts.ui.theme.MonoMotion
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.HistoryEntry
import com.audio8.tts.ui.HistoryStatus
import com.audio8.tts.ui.PlaybackTarget
import com.audio8.tts.ui.ThemeMode
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.components.MonoConfirmDialog
import com.audio8.tts.ui.components.MonoEqualizerBars
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoIconButton
import com.audio8.tts.ui.components.MonoIcons
import com.audio8.tts.ui.components.MonoTextButton
import com.audio8.tts.ui.components.MonoTopBar
import com.audio8.tts.ui.components.monoClickable
import com.audio8.tts.ui.components.monoPlainClickable
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoTheme
import com.audio8.tts.ui.theme.MonoType
import androidx.compose.runtime.remember

@Composable
fun HistoryScreen(
    state: Audio8UiState,
    actions: Audio8Actions,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    Box(
        modifier = modifier.fillMaxSize().background(c.bg),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
            MonoTopBar(
                title = "历史",
                large = true,
                actions = {
                    if (state.history.isNotEmpty()) {
                        MonoIconButton(
                            icon = MonoIcons.Trash,
                            contentDescription = "清空历史",
                            onClick = { showClearConfirm = true },
                            tint = c.fgSecondary,
                        )
                    }
                    MonoIconButton(
                        icon = MonoIcons.Settings,
                        contentDescription = "设置",
                        onClick = onOpenSettings,
                        tint = c.fgSecondary,
                    )
                },
            )

            if (state.history.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("暂无记录", style = MonoType.body, color = c.fgSecondary)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(bottom = MonoDimens.spaceXL),
                ) {
                    items(state.history, key = { it.id }) { entry ->
                        val playing = state.playback.isPlaying &&
                            state.playback.target == PlaybackTarget.HISTORY &&
                            state.playback.itemId == entry.id
                        val playable = entry.status == HistoryStatus.COMPLETED && !entry.audioPath.isNullOrBlank()

                        Column(Modifier.animateItem()) {
                            val rowShape = RoundedCornerShape(MonoDimens.radiusCard)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MonoDimens.listRowInset, vertical = 2.dp)
                                    .clip(rowShape)
                                    .heightIn(min = MonoDimens.listRowHeight)
                                    .monoClickable(
                                        shape = rowShape,
                                        pressOverlay = false,
                                        scaleOnPress = 0.985f,
                                        onClickLabel = "查看历史详情",
                                        onClick = { detailId = entry.id },
                                    )
                                    .padding(start = MonoDimens.listRowStart, end = MonoDimens.listRowEnd),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.size(MonoDimens.iconButton), contentAlignment = Alignment.Center) {
                                    if (playable) {
                                        Box(
                                            Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .background(if (playing) c.fg else c.tonal)
                                                .monoClickable(
                                                    shape = CircleShape,
                                                    pressOverlay = false,
                                                    scaleOnPress = 0.9f,
                                                    onClickLabel = if (playing) "停止播放" else "播放历史音频",
                                                    onClick = { actions.onToggleHistoryPlayback(entry.id) },
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (playing) {
                                                MonoEqualizerBars(active = true, color = c.bg, barCount = 3)
                                            } else {
                                                Icon(
                                                    imageVector = MonoIcons.Play,
                                                    contentDescription = null,
                                                    tint = c.fg,
                                                    modifier = Modifier.size(MonoDimens.iconSmall),
                                                )
                                            }
                                        }
                                    } else {
                                        Box(
                                            Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(if (entry.status == HistoryStatus.FAILED) c.danger else c.fgTertiary)
                                                .semantics { contentDescription = if (entry.status == HistoryStatus.FAILED) "合成失败" else "已取消" },
                                        )
                                    }
                                }

                                Column(Modifier.weight(1f).padding(start = MonoDimens.spaceM)) {
                                    Text(
                                        entry.text,
                                        style = MonoType.bodyMedium,
                                        color = c.fg,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    val meta = buildList {
                                        add(UiFormat.time(entry.createdAtEpochMs))
                                        if (entry.voiceName.isNotBlank()) add(entry.voiceName)
                                        if (entry.durationMs > 0) add(UiFormat.durationSec(entry.durationMs))
                                    }.joinToString(" · ")
                                    Text(
                                        meta,
                                        style = MonoType.meta,
                                        color = c.fgSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                                                    }
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        MonoConfirmDialog(
            title = "清空历史",
            message = "将删除全部 ${state.history.size} 条历史记录及其本地音频，不可撤销。",
            confirmText = "清空",
            dismissText = "取消",
            destructive = true,
            onConfirm = {
                actions.onClearHistory()
                showClearConfirm = false
            },
            onDismiss = { showClearConfirm = false },
        )
    }

    val currentDetailId = detailId
    if (currentDetailId != null) {
        val entry = state.history.firstOrNull { it.id == currentDetailId }
        if (entry != null) {
            HistoryDetailSheet(
                entry = entry,
                state = state,
                actions = actions,
                onDismiss = { detailId = null },
            )
        } else {
            LaunchedEffect(currentDetailId) { detailId = null }
        }
    }
}

@Preview(name = "History Dark", showBackground = true, backgroundColor = 0xFF000000, widthDp = 393, heightDp = 852)
@Composable
private fun HistoryDarkPreview() {
    MonoTheme(ThemeMode.DARK) {
        HistoryScreen(
            state = Audio8UiState(
                privacyAccepted = true,
                history = listOf(
                    HistoryEntry("h1", System.currentTimeMillis() - 60_000L, "今天是个适合测试声音的好日子。", Audio8ModelId.PREVIEW_0_1B, voiceName = "元气女声", audioPath = "/tmp/a.wav", durationMs = 3110L),
                    HistoryEntry("h2", System.currentTimeMillis() - 3_600_000L, "一条失败的合成记录。", Audio8ModelId.PREVIEW_0_1B, status = HistoryStatus.FAILED, error = "模拟失败"),
                ),
            ),
            actions = Audio8Actions(),
            onOpenSettings = {},
        )
    }
}

@Preview(name = "History Light Empty", showBackground = true, widthDp = 393, heightDp = 852)
@Composable
private fun HistoryLightEmptyPreview() {
    MonoTheme(ThemeMode.LIGHT) {
        HistoryScreen(
            state = Audio8UiState(privacyAccepted = true),
            actions = Audio8Actions(),
            onOpenSettings = {},
        )
    }
}
