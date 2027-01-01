package com.audio8.tts.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.clip
import com.audio8.tts.ui.theme.MonoMotion
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.components.MonoConfirmDialog
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoIconButton
import com.audio8.tts.ui.components.MonoIcons
import com.audio8.tts.ui.components.MonoInfoSheet
import com.audio8.tts.ui.components.MonoSecondaryButton
import com.audio8.tts.ui.components.MonoTopBar
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoType
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding

@Composable
fun StorageScreen(
    state: Audio8UiState,
    actions: Audio8Actions,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    var confirmClear by remember { mutableStateOf(false) }
    var showCacheInfo by remember { mutableStateOf(false) }
    val u = state.storageUsage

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
        Column(Modifier.widthIn(max = MonoDimens.maxContentWidth).fillMaxSize()) {
            MonoTopBar(title = "存储空间", onBack = onBack)

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MonoDimens.pageHorizontal)
                    .padding(top = MonoDimens.spaceM, bottom = MonoDimens.spaceXL),
            ) {
                val mW by animateFloatAsState((u.modelsBytes ?: 0L).toFloat(), MonoMotion.liquid, label = "storageModels")
                val vW by animateFloatAsState((u.voicesBytes ?: 0L).toFloat(), MonoMotion.liquid, label = "storageVoices")
                val hW by animateFloatAsState((u.historyBytes ?: 0L).toFloat(), MonoMotion.liquid, label = "storageHistory")
                val cW by animateFloatAsState((u.cacheBytes ?: 0L).toFloat(), MonoMotion.liquid, label = "storageCache")
                androidx.compose.foundation.Canvas(
                    Modifier.fillMaxWidth().padding(top = MonoDimens.spaceS, bottom = MonoDimens.spaceL).height(14.dp),
                ) {
                    val totalW = mW + vW + hW + cW
                    val barH = size.height
                    if (totalW <= 0.5f) {
                        drawRoundRect(
                            color = c.tonalStrong,
                            topLeft = androidx.compose.ui.geometry.Offset.Zero,
                            size = androidx.compose.ui.geometry.Size(size.width, barH),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(barH / 2f, barH / 2f),
                        )
                    } else {
                        val alphas = floatArrayOf(0.88f, 0.56f, 0.32f, 0.16f)
                        val values = floatArrayOf(mW, vW, hW, cW)
                        val present = values.indices.filter { values[it] > 0.5f }
                        val rawShares = present.map { (values[it] / totalW).coerceAtLeast(0.08f) }
                        val shareSum = rawShares.sum()
                        val gap = 4.dp.toPx()
                        val avail = (size.width - gap * (present.size - 1)).coerceAtLeast(1f)
                        var x = 0f
                        present.forEachIndexed { k, segIdx ->
                            val segW = avail * (rawShares[k] / shareSum)
                            drawRoundRect(
                                color = c.fg.copy(alpha = alphas[segIdx]),
                                topLeft = androidx.compose.ui.geometry.Offset(x, 0f),
                                size = androidx.compose.ui.geometry.Size(segW, barH),
                                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barH / 2f, barH / 2f),
                            )
                            x += segW + gap
                        }
                    }
                }
                StorageFact("模型", u.modelsBytes, alpha = 0.88f)
                StorageFact("克隆音色", u.voicesBytes, alpha = 0.56f)
                StorageFact("历史音频", u.historyBytes, alpha = 0.32f)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = MonoDimens.rowHeight),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(c.fg.copy(alpha = 0.16f)))
                        Spacer(Modifier.width(MonoDimens.spaceS))
                        Text("缓存与输出", style = MonoType.bodyMedium, color = c.fg, maxLines = 1)
                        MonoIconButton(
                            icon = MonoIcons.Info,
                            contentDescription = "缓存说明",
                            onClick = { showCacheInfo = true },
                            tint = c.fgTertiary,
                            iconSize = MonoDimens.iconSmall,
                            size = MonoDimens.iconButtonSmall,
                        )
                    }
                    Text(
                        u.cacheBytes?.let { UiFormat.bytes(it) } ?: "—",
                        style = MonoType.mono,
                        color = c.fg,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(MonoDimens.spaceXS))
                StorageFact("合计", u.totalBytes)
                StorageFact("设备可用存储", state.hardware.availableStorageBytes)

                Spacer(Modifier.height(MonoDimens.spaceXL))
                MonoSecondaryButton(
                    text = "清空历史记录",
                    onClick = { confirmClear = true },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = state.history.isNotEmpty(),
                    contentColor = if (state.history.isNotEmpty()) c.danger else null,
                )
            }
        }
    }

    if (confirmClear) {
        MonoConfirmDialog(
            title = "清空历史记录",
            message = "将删除全部 ${state.history.size} 条历史记录及其本地音频，不影响已下载模型和音色库。",
            confirmText = "清空",
            dismissText = "取消",
            destructive = true,
            onConfirm = {
                actions.onClearHistory()
                confirmClear = false
            },
            onDismiss = { confirmClear = false },
        )
    }

    if (showCacheInfo) {
        MonoInfoSheet(
            title = "缓存与输出",
            body = "包含本机合成输出缓存目录与分享临时目录，不含已安装模型、已保存音色和历史记录音频。\n\n清理历史记录只会删除历史条目对应的历史音频文件。",
            onDismiss = { showCacheInfo = false },
        )
    }
}

@Composable
private fun StorageFact(label: String, bytes: Long?, alpha: Float? = null) {
    val c = LocalMonoColors.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = MonoDimens.rowHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (alpha != null) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(c.fg.copy(alpha = alpha)))
                Spacer(Modifier.width(MonoDimens.spaceS))
            }
            Text(label, style = MonoType.bodyMedium, color = if (alpha != null) c.fg else c.fgSecondary, maxLines = 1)
        }
        Text(bytes?.let { UiFormat.bytes(it) } ?: "—", style = MonoType.mono, color = c.fg, maxLines = 1)
    }
}

