package com.audio8.tts.ui.update

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.UpdatePhase
import com.audio8.tts.ui.UpdateState
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoIcons
import com.audio8.tts.ui.components.MonoLinearProgress
import com.audio8.tts.ui.components.MonoPrimaryButton
import com.audio8.tts.ui.components.MonoPulseDot
import com.audio8.tts.ui.components.MonoSecondaryButton
import com.audio8.tts.ui.components.MonoSectionHeader
import com.audio8.tts.ui.components.MonoSegmented
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoMotion
import com.audio8.tts.ui.theme.MonoType
import com.audio8.tts.update.UpdatePolicy

/**
 * "应用更新" settings section — the Compose counterpart of PaperLens' settings update block:
 * version overview with manual check, three-way update policy, and a live update card
 * (available → downloading → ready → error) with monochrome hairlines and tabular numerals.
 */
@Composable
fun UpdateSettingsSection(
    update: UpdateState,
    actions: Audio8Actions,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    Column(modifier.fillMaxWidth()) {
        MonoSectionHeader("应用更新")
        UpdateOverview(update, actions)
        Spacer(Modifier.height(6.dp))
        UpdatePolicyRow(update, actions)

        AnimatedVisibility(
            visible = update.update != null,
            enter = expandVertically(MonoMotion.expandSize) + fadeIn(MonoMotion.crossfade),
            exit = shrinkVertically(MonoMotion.expandSize) + fadeOut(MonoMotion.crossfade),
        ) {
            UpdateCard(update, actions)
        }
    }
}

@Composable
private fun UpdateOverview(update: UpdateState, actions: Audio8Actions) {
    val c = LocalMonoColors.current
    val busy = update.phase == UpdatePhase.CHECKING || update.phase == UpdatePhase.DOWNLOADING
    val failed = update.phase == UpdatePhase.ERROR

    Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("当前版本", style = MonoType.meta, color = c.fgSecondary)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "v${update.currentVersion}",
                    style = MonoType.monoDisplay.copy(fontSize = 30.sp, lineHeight = 36.sp),
                    color = c.fg,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(12.dp))
            MonoSecondaryButton(
                text = if (update.phase == UpdatePhase.CHECKING) "检查中" else "检查更新",
                onClick = actions.onCheckUpdate,
                enabled = !busy,
                loading = update.phase == UpdatePhase.CHECKING,
                minHeight = 44.dp,
                contentDescription = "检查更新",
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoPulseDot(
                pulsing = busy,
                color = when {
                    failed -> c.danger
                    update.phase == UpdatePhase.IDLE -> c.fgTertiary
                    else -> c.fg
                },
                coreSize = 6.dp,
            )
            Spacer(Modifier.width(2.dp))
            Text(
                text = statusLine(update),
                style = MonoType.label,
                color = if (failed) c.danger else c.fg,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = buildString {
                val last = update.lastCheckAtEpochMs
                append(
                    when {
                        last != null -> "上次检查 ${UiFormat.shortDate(last)}"
                        update.phase == UpdatePhase.READY -> "启动自检发现已缓存的安装包"
                        else -> "尚未检查过更新"
                    },
                )
                if (update.update != null && (update.phase == UpdatePhase.AVAILABLE || update.phase == UpdatePhase.READY)) {
                    update.update.version.takeIf { it.isNotBlank() }?.let { append(" · 目标版本 v$it") }
                }
            },
            style = MonoType.meta,
            color = c.fgSecondary,
        )
    }
}

private fun statusLine(update: UpdateState): String = when (update.phase) {
    UpdatePhase.IDLE -> if (update.lastCheckAtEpochMs != null) "已是最新版本" else "尚未检查过更新"
    UpdatePhase.CHECKING -> "正在检查更新…"
    UpdatePhase.AVAILABLE -> "发现新版本 v${update.update?.version.orEmpty()}"
    UpdatePhase.DOWNLOADING -> {
        val percent = update.progress?.let { "${(it * 100).toInt()}%" } ?: "…"
        "正在下载 v${update.update?.version.orEmpty()} · $percent"
    }
    UpdatePhase.READY -> "v${update.update?.version.orEmpty()} 已下载，等待安装"
    UpdatePhase.ERROR -> update.error?.takeIf { it.isNotBlank() } ?: "更新失败"
}

@Composable
private fun UpdatePolicyRow(update: UpdateState, actions: Audio8Actions) {
    val c = LocalMonoColors.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("更新策略", style = MonoType.bodyMedium, color = c.fg, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        MonoSegmented(
            options = UpdatePolicy.entries.map { it.label },
            selectedIndex = UpdatePolicy.entries.indexOf(update.policy).coerceAtLeast(0),
            onSelect = { index -> actions.onSetUpdatePolicy(UpdatePolicy.entries[index]) },
            compact = true,
            modifier = Modifier.selectableGroup(),
        )
    }
}

@Composable
private fun UpdateCard(update: UpdateState, actions: Audio8Actions) {
    val c = LocalMonoColors.current
    val info = update.update ?: return
    val shape = RoundedCornerShape(MonoDimens.radiusControl)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(c.tonal)
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = cardEyebrow(update.phase),
                    style = MonoType.monoSmall,
                    color = if (update.phase == UpdatePhase.ERROR) c.danger else c.fgSecondary,
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("v${update.currentVersion}", style = MonoType.monoSmall, color = c.fgTertiary, maxLines = 1)
                    Text(" → ", style = MonoType.monoSmall, color = c.fgTertiary)
                    Text(
                        text = "v${info.version}",
                        style = MonoType.monoValue.copy(fontSize = 18.sp, lineHeight = 24.sp),
                        color = c.fg,
                        maxLines = 1,
                    )
                }
            }
            if (update.phase == UpdatePhase.DOWNLOADING) {
                Text(
                    text = update.progress?.let { "${(it * 100).toInt()}%" } ?: "…",
                    style = MonoType.monoValue,
                    color = c.fg,
                    maxLines = 1,
                )
            }
        }

        if (update.phase == UpdatePhase.DOWNLOADING) {
            Spacer(Modifier.height(14.dp))
            MonoLinearProgress(update.progress, height = 3.dp)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                val total = update.totalBytes
                Text(
                    text = if (total != null && total > 0L) {
                        "${UiFormat.bytes(update.downloadedBytes)} / ${UiFormat.bytes(total)}"
                    } else {
                        UiFormat.bytes(update.downloadedBytes)
                    },
                    style = MonoType.monoSmall,
                    color = c.fgSecondary,
                    modifier = Modifier.weight(1f),
                )
                if (update.speedBytesPerSec > 0.0) {
                    Text(
                        text = buildString {
                            append(UiFormat.speed(update.speedBytesPerSec))
                            update.etaSeconds?.let { append(" · 剩余 ${UiFormat.eta(it)}") }
                        },
                        style = MonoType.monoSmall,
                        color = c.fgSecondary,
                        maxLines = 1,
                    )
                }
            }
        }

        if (update.phase == UpdatePhase.READY) {
            Spacer(Modifier.height(12.dp))
            Icon(MonoIcons.Check, contentDescription = "安装包校验完成", tint = c.fg, modifier = Modifier.size(20.dp))
        }

        if (update.phase == UpdatePhase.ERROR && !update.error.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(update.error, style = MonoType.meta, color = c.danger)
        }

        if (update.phase == UpdatePhase.AVAILABLE || update.phase == UpdatePhase.ERROR) {
            val meta = buildString {
                info.sizeBytes?.let { append("安装包 ${UiFormat.bytes(it)}") }
                if (info.sha256 != null) {
                    if (isNotEmpty()) append(" · ")
                    append("SHA-256 校验")
                }
            }
            if (meta.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(meta, style = MonoType.meta, color = c.fgSecondary)
            }
        }

        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when (update.phase) {
                UpdatePhase.AVAILABLE -> {
                    MonoSecondaryButton("更新详情", actions.onOpenUpdateSheet, Modifier.weight(1f))
                    MonoPrimaryButton("立即更新", actions.onDownloadUpdate, Modifier.weight(1f), minHeight = 48.dp)
                }
                UpdatePhase.DOWNLOADING -> {
                    MonoSecondaryButton(
                        text = "取消下载",
                        onClick = actions.onCancelUpdateDownload,
                        modifier = Modifier.weight(1f),
                        contentColor = c.danger,
                    )
                    MonoPrimaryButton("查看进度", actions.onOpenUpdateSheet, Modifier.weight(1f), minHeight = 48.dp)
                }
                UpdatePhase.READY -> {
                    MonoSecondaryButton("更新详情", actions.onOpenUpdateSheet, Modifier.weight(1f))
                    MonoPrimaryButton(
                        text = if (update.canInstallPackages) "安装更新" else "去允许安装",
                        onClick = actions.onInstallUpdate,
                        modifier = Modifier.weight(1f),
                        minHeight = 48.dp,
                    )
                }
                UpdatePhase.ERROR -> {
                    MonoSecondaryButton("更新详情", actions.onOpenUpdateSheet, Modifier.weight(1f))
                    MonoPrimaryButton("重试下载", actions.onDownloadUpdate, Modifier.weight(1f), minHeight = 48.dp)
                }
                else -> Unit
            }
        }
    }
}

private fun cardEyebrow(phase: UpdatePhase): String = when (phase) {
    UpdatePhase.DOWNLOADING -> "正在下载"
    UpdatePhase.READY -> "更新就绪"
    UpdatePhase.ERROR -> "下载失败"
    else -> "发现新版本"
}
