package com.audio8.tts.ui.update

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.UpdatePhase
import com.audio8.tts.ui.UpdateState
import com.audio8.tts.ui.components.MonoFactRow
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoIcons
import com.audio8.tts.ui.components.MonoLinearProgress
import com.audio8.tts.ui.components.MonoPrimaryButton
import com.audio8.tts.ui.components.MonoSecondaryButton
import com.audio8.tts.ui.components.MonoSheet
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Bottom-sheet update panel — the Compose counterpart of PaperLens' UpdateDialog:
 * release summary, scrollable changelog, live download progress, and phase-specific actions
 * (install now / background download / cancel / retry).
 */
@Composable
fun UpdateSheet(state: UpdateState, actions: Audio8Actions) {
    val info = state.update ?: return
    if (!state.sheetOpen) return
    val c = LocalMonoColors.current

    MonoSheet(title = "应用更新", onDismiss = actions.onCloseUpdateSheet) {
        Text(
            text = when (state.phase) {
                UpdatePhase.READY -> "更新就绪"
                UpdatePhase.DOWNLOADING -> "正在下载"
                UpdatePhase.ERROR -> "下载失败"
                UpdatePhase.CHECKING -> "正在检查"
                else -> "发现新版本"
            },
            style = MonoType.monoSmall,
            color = c.fgSecondary,
        )
        Spacer(Modifier.height(MonoDimens.spaceXS))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "v${info.version}",
                style = MonoType.monoTitle,
                color = c.fg,
                maxLines = 1,
            )
            Spacer(Modifier.width(MonoDimens.spaceM))
            Text(
                text = "当前 v${state.currentVersion}",
                style = MonoType.monoSmall,
                color = c.fgSecondary,
                modifier = Modifier.padding(bottom = 5.dp),
            )
        }

        Spacer(Modifier.height(MonoDimens.spaceL))
        MonoFactRow("安装包大小", info.sizeBytes?.let { UiFormat.bytes(it) } ?: "未知")
        formatPublishedAt(info.publishedAt)?.let { MonoFactRow("发布时间", it) }
        MonoFactRow(
            label = "完整性校验",
            value = if (info.sha256 != null) "SHA-256 · ${info.sha256.take(8)}…" else "大小校验",
            hairline = false,
            valueColor = c.fgSecondary,
        )

        Spacer(Modifier.height(MonoDimens.spaceL))
        Text("更新日志", style = MonoType.label, color = c.fg)
        Spacer(Modifier.height(MonoDimens.spaceS))
        val notesShape = RoundedCornerShape(MonoDimens.radiusControl)
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 208.dp)
                .clip(notesShape)
                .background(c.tonal)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = MonoDimens.spaceL, vertical = MonoDimens.spaceM),
        ) {
            UpdateNotesView(notes = info.notes)
        }

        Spacer(Modifier.height(MonoDimens.spaceL))
        when (state.phase) {
            UpdatePhase.DOWNLOADING -> DownloadProgressBlock(state)
            UpdatePhase.READY -> ReadyBlock(state)
            UpdatePhase.ERROR -> state.error?.takeIf { it.isNotBlank() }?.let { ErrorBox(it) }
            UpdatePhase.AVAILABLE -> Unit
            else -> Unit
        }

        Spacer(Modifier.height(MonoDimens.spaceXL))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceM)) {
            when (state.phase) {
                UpdatePhase.AVAILABLE -> {
                    MonoSecondaryButton("稍后", actions.onCloseUpdateSheet, Modifier.weight(1f))
                    MonoPrimaryButton("立即更新", actions.onDownloadUpdate, Modifier.weight(1f))
                }
                UpdatePhase.DOWNLOADING -> {
                    MonoSecondaryButton(
                        text = "取消下载",
                        onClick = actions.onCancelUpdateDownload,
                        modifier = Modifier.weight(1f),
                        contentColor = c.danger,
                    )
                    MonoPrimaryButton("后台下载", actions.onCloseUpdateSheet, Modifier.weight(1f))
                }
                UpdatePhase.READY -> {
                    MonoSecondaryButton("稍后", actions.onCloseUpdateSheet, Modifier.weight(1f))
                    MonoPrimaryButton(
                        text = if (state.canInstallPackages) "安装更新" else "去允许安装",
                        onClick = actions.onInstallUpdate,
                        modifier = Modifier.weight(1f),
                    )
                }
                UpdatePhase.ERROR -> {
                    MonoSecondaryButton("关闭", actions.onCloseUpdateSheet, Modifier.weight(1f))
                    MonoPrimaryButton("重试下载", actions.onDownloadUpdate, Modifier.weight(1f))
                }
                UpdatePhase.CHECKING, UpdatePhase.IDLE -> {
                    MonoSecondaryButton("关闭", actions.onCloseUpdateSheet, Modifier.weight(1f))
                }
            }
        }
        Spacer(Modifier.height(MonoDimens.spaceXS))
    }
}

@Composable
private fun DownloadProgressBlock(state: UpdateState) {
    val c = LocalMonoColors.current
    val progress = state.progress
    val percentText = progress?.let { String.format(Locale.US, "%.1f%%", it * 100f) } ?: "…"
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Text(
            text = percentText,
            style = MonoType.monoTitle,
            color = c.fg,
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        val total = state.totalBytes
        val sizeText = if (total != null && total > 0L) {
            "${UiFormat.bytes(state.downloadedBytes)} / ${UiFormat.bytes(total)}"
        } else {
            UiFormat.bytes(state.downloadedBytes)
        }
        Text(
            text = sizeText,
            style = MonoType.monoSmall,
            color = c.fgSecondary,
            maxLines = 1,
            modifier = Modifier.padding(bottom = MonoDimens.spaceXS),
        )
    }
    Spacer(Modifier.height(MonoDimens.spaceM))
    MonoLinearProgress(progress, height = 3.dp)
    Spacer(Modifier.height(MonoDimens.spaceS))
    Text(
        text = buildString {
            if (state.speedBytesPerSec > 0.0) append("${UiFormat.speed(state.speedBytesPerSec)} · ")
            append(state.etaSeconds?.let { "剩余 ${UiFormat.eta(it)}" } ?: "正在估算剩余时间…")
        },
        style = MonoType.meta,
        color = c.fgSecondary,
    )
}

@Composable
private fun ReadyBlock(state: UpdateState) {
    val c = LocalMonoColors.current
    val info = state.update ?: return
    val shape = RoundedCornerShape(MonoDimens.radiusControl)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.tonal)
            .padding(horizontal = MonoDimens.spaceL, vertical = MonoDimens.spaceM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MonoIcons.Check, contentDescription = null, tint = c.fg, modifier = Modifier.size(MonoDimens.icon))
        Spacer(Modifier.width(MonoDimens.spaceM))
        Column(Modifier.weight(1f)) {
            Text("安装包已就绪", style = MonoType.label, color = c.fg)
            val detail = buildString {
                info.sizeBytes?.let { append(UiFormat.bytes(it)) }
                if (info.sha256 != null) {
                    if (isNotEmpty()) append(" · ")
                    append("SHA-256 已校验")
                } else if (isNotEmpty()) {
                    append(" · 大小已校验")
                }
            }.ifEmpty { "已通过完整性校验" }
            Text(detail, style = MonoType.meta, color = c.fgSecondary)
        }
    }

}

@Composable
private fun ErrorBox(message: String) {
    val c = LocalMonoColors.current
    val shape = RoundedCornerShape(MonoDimens.radiusControl)
    Text(
        text = message,
        style = MonoType.meta,
        color = c.danger,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.danger.copy(alpha = 0.10f))
            .padding(horizontal = MonoDimens.spaceL, vertical = MonoDimens.spaceM),
    )
}

private fun formatPublishedAt(iso: String?): String? {
    if (iso.isNullOrBlank()) return null
    return runCatching {
        val instant = Instant.parse(iso)
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(instant)
    }.getOrNull() ?: iso
}
