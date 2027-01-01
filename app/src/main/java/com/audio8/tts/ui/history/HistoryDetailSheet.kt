package com.audio8.tts.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.HistoryEntry
import com.audio8.tts.ui.HistoryStatus
import com.audio8.tts.ui.PlaybackTarget
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.components.MonoConfirmDialog
import com.audio8.tts.ui.components.MonoFactRow
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoPrimaryButton
import com.audio8.tts.ui.components.MonoSecondaryButton
import com.audio8.tts.ui.components.MonoSheet
import com.audio8.tts.ui.components.MonoTextButton
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoType
import java.util.Locale

@Composable
fun HistoryDetailSheet(
    entry: HistoryEntry,
    state: Audio8UiState,
    actions: Audio8Actions,
    onDismiss: () -> Unit,
) {
    val c = LocalMonoColors.current
    var confirmDelete by remember { mutableStateOf(false) }

    val playing = state.playback.isPlaying &&
        state.playback.target == PlaybackTarget.HISTORY &&
        state.playback.itemId == entry.id
    val playable = entry.status == HistoryStatus.COMPLETED && !entry.audioPath.isNullOrBlank()

    MonoSheet(title = "记录详情", onDismiss = onDismiss) {
        SelectionContainer {
            Text(entry.text, style = MonoType.bodyMedium, color = c.fg)
        }
        Spacer(Modifier.height(MonoDimens.spaceL))

        MonoFactRow("时间", UiFormat.fullDateTime(entry.createdAtEpochMs))
        MonoFactRow(
            label = "状态",
            value = when (entry.status) {
                HistoryStatus.COMPLETED -> "已完成"
                HistoryStatus.FAILED -> "失败"
                HistoryStatus.CANCELLED -> "取消"
            },
            monoValue = false,
            valueColor = if (entry.status == HistoryStatus.FAILED) c.danger else c.fg,
        )
        MonoFactRow("模型与精度", "${entry.model.shortName} · ${entry.quantization.ifBlank { entry.model.quantization }}")
        if (entry.voiceName.isNotBlank()) MonoFactRow("音色", entry.voiceName, monoValue = false)
        entry.language?.let { MonoFactRow("标注语言", it.label, monoValue = false) }
        if (entry.durationMs > 0) {
            MonoFactRow("时长", UiFormat.durationSec(entry.durationMs, 2))
            MonoFactRow("采样率", String.format(Locale.US, "%.1f kHz", entry.sampleRate / 1000.0))
        }
        entry.metrics?.let { m ->
            MonoFactRow("总耗时", UiFormat.millis(m.totalMs))
            MonoFactRow("首包延迟", UiFormat.millis(m.firstAudioMs))
            MonoFactRow("RTF", UiFormat.rtf(m.rtf))
            MonoFactRow("峰值内存", if (m.peakMemoryBytes > 0) UiFormat.bytes(m.peakMemoryBytes) else "—", hairline = false)
        }

        if (!entry.error.isNullOrBlank()) {
            Spacer(Modifier.height(MonoDimens.spaceM))
            SelectionContainer {
                Text(entry.error, style = MonoType.meta, color = c.danger)
            }
        }

        Spacer(Modifier.height(MonoDimens.spaceXL))
        if (playable) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceM)) {
                MonoPrimaryButton(
                    text = if (playing) "停止" else "播放",
                    onClick = { actions.onToggleHistoryPlayback(entry.id) },
                    modifier = Modifier.weight(1.2f),
                )
                MonoSecondaryButton(
                    text = "导出",
                    onClick = { actions.onExportHistoryWav(entry.id) },
                    modifier = Modifier.weight(1f),
                )
            }
        } else if (!entry.audioPath.isNullOrBlank()) {
            MonoSecondaryButton(
                text = "导出音频",
                onClick = { actions.onExportHistoryWav(entry.id) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(MonoDimens.spaceS))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            MonoTextButton("删除记录", onClick = { confirmDelete = true }, color = c.danger)
        }
    }

    if (confirmDelete) {
        MonoConfirmDialog(
            title = "删除记录",
            message = "将删除这条记录及对应的本地音频，不可撤销。",
            confirmText = "删除",
            destructive = true,
            onConfirm = {
                confirmDelete = false
                onDismiss()
                actions.onDeleteHistory(entry.id)
            },
            onDismiss = { confirmDelete = false },
        )
    }
}
