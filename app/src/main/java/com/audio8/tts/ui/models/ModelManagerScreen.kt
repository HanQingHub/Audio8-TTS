package com.audio8.tts.ui.models

import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.graphicsLayer
import com.audio8.tts.ui.theme.MonoMotion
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.Audio8ModelSpecs
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.LightModelStatus
import com.audio8.tts.ui.QualityModelStatus
import com.audio8.tts.ui.ThemeMode
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.components.MonoConfirmDialog
import com.audio8.tts.ui.components.MonoFactRow
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoIcons
import com.audio8.tts.ui.components.MonoLinearProgress
import com.audio8.tts.ui.components.MonoPrimaryButton
import com.audio8.tts.ui.components.MonoSecondaryButton
import com.audio8.tts.ui.components.MonoSettingRow
import com.audio8.tts.ui.components.MonoSwitch
import com.audio8.tts.ui.components.MonoTextButton
import com.audio8.tts.ui.components.MonoTopBar
import com.audio8.tts.ui.components.monoPlainClickable
import com.audio8.tts.ui.isModelInstalled
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoTheme
import com.audio8.tts.ui.theme.MonoType
import java.util.Locale
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding

private fun fmtBytes(b: Long?): String = b?.let { UiFormat.bytes(it) } ?: "—"

@Composable
fun ModelManagerScreen(
    state: Audio8UiState,
    actions: Audio8Actions,
    onBack: () -> Unit,
    onOpenSources: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    var showCancelConfirm by rememberSaveable { mutableStateOf(false) }
    var hardwareOpen by rememberSaveable { mutableStateOf(false) }
    var reasonsOpen by rememberSaveable { mutableStateOf(false) }

    val light = state.models.light
    val quality = state.models.quality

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
            MonoTopBar(title = "模型管理", onBack = onBack)

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MonoDimens.pageHorizontal)
                    .padding(bottom = MonoDimens.spaceXL),
            ) {
                Spacer(Modifier.height(MonoDimens.spaceS))

                // 0.1B block
                val lProgress = if (light.totalBytes > 0) {
                    (light.downloadedBytes.toFloat() / light.totalBytes).coerceIn(0f, 1f)
                } else 0f
                Column(Modifier.fillMaxWidth().padding(vertical = MonoDimens.spaceM)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("0.1B", style = MonoType.bodyMedium, color = c.fg, maxLines = 1)
                        Spacer(Modifier.width(MonoDimens.spaceS))
                        Text(
                            "INT8 · ${
                                light.totalBytes.takeIf { it > 0 }?.let { UiFormat.bytes(it) }
                                    ?: Audio8ModelSpecs.LIGHT_PACKAGE_LABEL
                            }",
                            style = MonoType.meta,
                            color = c.fgSecondary,
                            maxLines = 1,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = when (light.status) {
                                LightModelStatus.READY -> if (light.loaded) "已载入" else "已安装"
                                LightModelStatus.LOADING -> "载入中"
                                LightModelStatus.DOWNLOADING -> "${(lProgress * 100).toInt()}%"
                                LightModelStatus.PAUSED -> "已暂停"
                                LightModelStatus.VERIFYING -> "校验中"
                                LightModelStatus.FAILED -> "失败"
                                LightModelStatus.NOT_DOWNLOADED -> "未下载"
                            },
                            style = MonoType.monoSmall,
                            color = if (light.status == LightModelStatus.FAILED) c.danger else c.fgSecondary,
                            maxLines = 1,
                        )
                    }

                    when (light.status) {
                        LightModelStatus.DOWNLOADING, LightModelStatus.PAUSED -> {
                            Spacer(Modifier.height(MonoDimens.spaceM))
                            MonoLinearProgress(progress = lProgress, modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(MonoDimens.spaceS))
                            val line = buildList {
                                add("${UiFormat.bytes(light.downloadedBytes)} / ${UiFormat.bytes(light.totalBytes)}")
                                if (light.status == LightModelStatus.DOWNLOADING && light.speedBytesPerSec > 0) {
                                    add(UiFormat.speed(light.speedBytesPerSec))
                                }
                                if (light.status == LightModelStatus.DOWNLOADING && light.etaSeconds != null) {
                                    add("剩余 ${UiFormat.eta(light.etaSeconds)}")
                                }
                            }.joinToString(" · ")
                            Text(line, style = MonoType.monoSmall, color = c.fgSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val detailLine = listOfNotNull(light.currentSource, light.currentFile).joinToString(" · ")
                            if (detailLine.isNotEmpty()) {
                                Spacer(Modifier.height(MonoDimens.spaceXS))
                                Text(detailLine, style = MonoType.monoSmall, color = c.fgTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        else -> Unit
                    }

                    if (!light.pauseReason.isNullOrBlank() &&
                        light.status != LightModelStatus.FAILED &&
                        light.status != LightModelStatus.READY
                    ) {
                        Spacer(Modifier.height(MonoDimens.spaceS))
                        Text(light.pauseReason, style = MonoType.meta, color = c.fgSecondary)
                    }

                    if (light.status == LightModelStatus.VERIFYING) {
                        Spacer(Modifier.height(MonoDimens.spaceM))
                        MonoLinearProgress(progress = null, modifier = Modifier.fillMaxWidth())
                    }

                    if (!light.sha256Note.isNullOrBlank() && !light.sha256Verified) {
                        Spacer(Modifier.height(MonoDimens.spaceS))
                        Text(light.sha256Note!!, style = MonoType.meta, color = c.fgSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }

                    if (!light.error.isNullOrBlank() &&
                        (light.status == LightModelStatus.FAILED || light.status == LightModelStatus.PAUSED)
                    ) {
                        Spacer(Modifier.height(MonoDimens.spaceS))
                        Text(light.error, style = MonoType.meta, color = if (light.status == LightModelStatus.FAILED) c.danger else c.fgSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }

                    Column(Modifier.fillMaxWidth().padding(top = MonoDimens.spaceM)) {
                        when (light.status) {
                            LightModelStatus.NOT_DOWNLOADED -> Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                MonoPrimaryButton("下载", onClick = actions.onDownloadLight)
                            }
                            LightModelStatus.DOWNLOADING -> Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceS, Alignment.End),
                            ) {
                                MonoSecondaryButton("取消", onClick = { actions.onCancelLightDownload() })
                                MonoPrimaryButton("暂停", onClick = actions.onPauseLightDownload)
                            }
                            LightModelStatus.PAUSED -> Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceS, Alignment.End),
                            ) {
                                MonoSecondaryButton("取消", onClick = { actions.onCancelLightDownload() })
                                MonoPrimaryButton("继续", onClick = actions.onResumeLightDownload)
                            }
                            LightModelStatus.FAILED -> Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                MonoTextButton("重试", onClick = actions.onRetryLight)
                            }
                            LightModelStatus.READY -> Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceS, Alignment.End),
                            ) {
                                if (light.sha256Verified) {
                                    Icon(MonoIcons.Check, contentDescription = "SHA-256 已验证", tint = c.fgSecondary, modifier = Modifier.size(MonoDimens.iconSmall))
                                }
                                MonoSecondaryButton("校验", onClick = actions.onVerifyLight)
                                if (state.currentModel != Audio8ModelId.PREVIEW_0_1B) {
                                    MonoPrimaryButton(
                                        "使用",
                                        onClick = { actions.onSelectModel(Audio8ModelId.PREVIEW_0_1B) },
                                        enabled = !state.synthesis.phase.isActive,
                                    )
                                }
                            }
                            else -> Unit
                        }
                    }
                }

                Spacer(Modifier.height(MonoDimens.spaceM))

                // 0.6B block
                val qProgress = if (quality.totalBytes > 0) {
                    (quality.downloadedBytes.toFloat() / quality.totalBytes).coerceIn(0f, 1f)
                } else 0f
                Column(Modifier.fillMaxWidth().padding(vertical = MonoDimens.spaceM)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("0.6B", style = MonoType.bodyMedium, color = c.fg, maxLines = 1)
                        Spacer(Modifier.width(MonoDimens.spaceS))
                        Text(
                            "INT4 · ${
                                quality.totalBytes.takeIf { it > 0 }?.let { UiFormat.bytes(it) }
                                    ?: Audio8ModelSpecs.QUALITY_PACKAGE_LABEL
                            }",
                            style = MonoType.meta,
                            color = c.fgSecondary,
                            maxLines = 1,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = when (quality.status) {
                                QualityModelStatus.INSTALLED -> if (quality.loaded) "已载入" else "已安装"
                                QualityModelStatus.LOADING -> "载入中"
                                QualityModelStatus.DOWNLOADING -> "${(qProgress * 100).toInt()}%"
                                QualityModelStatus.PAUSED -> "已暂停"
                                QualityModelStatus.VERIFYING -> "校验中"
                                QualityModelStatus.FAILED -> "失败"
                                QualityModelStatus.NOT_DOWNLOADED -> "未下载"
                            },
                            style = MonoType.monoSmall,
                            color = if (quality.status == QualityModelStatus.FAILED) c.danger else c.fgSecondary,
                            maxLines = 1,
                        )
                    }

                    when (quality.status) {
                        QualityModelStatus.DOWNLOADING, QualityModelStatus.PAUSED -> {
                            Spacer(Modifier.height(MonoDimens.spaceM))
                            MonoLinearProgress(progress = qProgress, modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(MonoDimens.spaceS))
                            val line = buildList {
                                add("${UiFormat.bytes(quality.downloadedBytes)} / ${UiFormat.bytes(quality.totalBytes)}")
                                if (quality.status == QualityModelStatus.DOWNLOADING && quality.speedBytesPerSec > 0) {
                                    add(UiFormat.speed(quality.speedBytesPerSec))
                                }
                                if (quality.status == QualityModelStatus.DOWNLOADING && quality.etaSeconds != null) {
                                    add("剩余 ${UiFormat.eta(quality.etaSeconds)}")
                                }
                            }.joinToString(" · ")
                            Text(line, style = MonoType.monoSmall, color = c.fgSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val detailLine = listOfNotNull(quality.currentSource, quality.currentFile).joinToString(" · ")
                            if (detailLine.isNotEmpty()) {
                                Spacer(Modifier.height(MonoDimens.spaceXS))
                                Text(detailLine, style = MonoType.monoSmall, color = c.fgTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        else -> Unit
                    }

                    if (!quality.pauseReason.isNullOrBlank() &&
                        quality.status != QualityModelStatus.FAILED &&
                        quality.status != QualityModelStatus.INSTALLED
                    ) {
                        Spacer(Modifier.height(MonoDimens.spaceS))
                        Text(quality.pauseReason, style = MonoType.meta, color = c.fgSecondary)
                    }

                    if (quality.status == QualityModelStatus.VERIFYING) {
                        Spacer(Modifier.height(MonoDimens.spaceM))
                        MonoLinearProgress(progress = null, modifier = Modifier.fillMaxWidth())
                    }

                    if (!quality.sha256Note.isNullOrBlank()) {
                        Spacer(Modifier.height(MonoDimens.spaceS))
                        Text(quality.sha256Note!!, style = MonoType.meta, color = c.fgSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }

                    if (!quality.error.isNullOrBlank() &&
                        (quality.status == QualityModelStatus.FAILED || quality.status == QualityModelStatus.PAUSED)
                    ) {
                        Spacer(Modifier.height(MonoDimens.spaceS))
                        Text(quality.error, style = MonoType.meta, color = if (quality.status == QualityModelStatus.FAILED) c.danger else c.fgSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }

                    // Action rows
                    Column(Modifier.fillMaxWidth().padding(top = MonoDimens.spaceM)) {
                        when (quality.status) {
                            QualityModelStatus.NOT_DOWNLOADED -> Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                MonoPrimaryButton("下载", onClick = actions.onDownloadQuality)
                            }
                            QualityModelStatus.DOWNLOADING -> Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceS, Alignment.End),
                            ) {
                                MonoSecondaryButton("取消", onClick = { showCancelConfirm = true })
                                MonoPrimaryButton("暂停", onClick = actions.onPauseDownload)
                            }
                            QualityModelStatus.PAUSED -> Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceS, Alignment.End),
                            ) {
                                MonoSecondaryButton("取消", onClick = { showCancelConfirm = true })
                                MonoPrimaryButton("继续", onClick = actions.onResumeDownload)
                            }
                            QualityModelStatus.FAILED -> Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceS, Alignment.End),
                            ) {
                                MonoTextButton("重试", onClick = actions.onRetryQuality)
                            }
                            QualityModelStatus.INSTALLED -> Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceS, Alignment.End),
                            ) {
                                if (quality.sha256Verified) {
                                    Icon(MonoIcons.Check, contentDescription = "SHA-256 已验证", tint = c.fgSecondary, modifier = Modifier.size(MonoDimens.iconSmall))
                                }
                                MonoSecondaryButton("校验", onClick = actions.onVerifyQuality)
                                if (state.currentModel != Audio8ModelId.PREVIEW_0_6B) {
                                    MonoPrimaryButton(
                                        "使用",
                                        onClick = { actions.onSelectModel(Audio8ModelId.PREVIEW_0_6B) },
                                        enabled = !state.synthesis.phase.isActive,
                                    )
                                }
                            }
                            else -> Unit
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                MonoSettingRow(
                    label = "下载源顺序",
                    onClick = onOpenSources,
                    showChevron = true,
                    hairline = false,
                )
                MonoSettingRow(
                    label = "仅 Wi-Fi 下载",
                    hairline = false,
                    trailing = {
                        MonoSwitch(state.wifiOnly, actions.onWifiOnlyChange, contentDescription = "仅 Wi-Fi 下载")
                    },
                )

                // Hardware, recommendation and benchmark section
                val hwAngle by animateFloatAsState(
                    targetValue = if (hardwareOpen) 0f else -90f,
                    animationSpec = MonoMotion.liquid,
                    label = "hwChevronAngle",
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MonoDimens.rowHeight)
                        .monoClickable(shape = RoundedCornerShape(MonoDimens.radiusControl), pressOverlay = false, scaleOnPress = 0.99f, onClick = { hardwareOpen = !hardwareOpen })
                        .padding(horizontal = MonoDimens.spaceXS, vertical = MonoDimens.spaceS),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("设备与基准", style = MonoType.bodyMedium, color = c.fg, modifier = Modifier.weight(1f))
                    Icon(
                        imageVector = MonoIcons.ChevronDown,
                        contentDescription = null,
                        tint = c.fgSecondary,
                        modifier = Modifier.size(MonoDimens.iconSmall).graphicsLayer { rotationZ = hwAngle },
                    )
                }

                AnimatedVisibility(
                    visible = hardwareOpen,
                    enter = expandVertically(MonoMotion.expandSize) + fadeIn(MonoMotion.fast),
                    exit = shrinkVertically(MonoMotion.expandSize) + fadeOut(MonoMotion.fast),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                    val hw = state.hardware
                    MonoFactRow("ABI", hw.abi ?: "—")
                    MonoFactRow(
                        "系统",
                        if (hw.androidRelease != null) "Android ${hw.androidRelease} (${hw.sdkInt ?: "?"})" else "—",
                    )
                    MonoFactRow("内存", "可用 ${fmtBytes(hw.availableMemoryBytes)} / ${fmtBytes(hw.totalMemoryBytes)}")
                    MonoFactRow(
                        "CPU",
                        buildList {
                            add(hw.cpuModel ?: "${hw.cpuCores ?: "—"} 核")
                            hw.cpuMaxFreqMhz?.let { add("$it MHz") }
                        }.joinToString(" · "),
                        monoValue = false,
                    )
                    MonoFactRow("存储可用", fmtBytes(hw.availableStorageBytes))
                    MonoFactRow(
                        "NNAPI",
                        when (hw.nnapiAvailable) {
                            true -> "可用"
                            false -> "不可用"
                            null -> "—"
                        },
                    )
                    if (hw.nnapiAvailable == false && !hw.nnapiNote.isNullOrBlank()) {
                        Spacer(Modifier.height(MonoDimens.spaceS))
                        Text(hw.nnapiNote!!, style = MonoType.meta, color = c.fgSecondary)
                    }
                    hw.error?.let {
                        Spacer(Modifier.height(MonoDimens.spaceS))
                        Text(it, style = MonoType.meta, color = c.danger)
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceS, Alignment.End),
                    ) {
                        MonoTextButton(
                            if (hw.isDetecting || hw.detected) "重新检测" else "检测硬件",
                            onClick = actions.onDetectHardware,
                            enabled = !hw.isDetecting,
                            color = c.fgSecondary,
                        )
                    }

                    // Recommendation
                    val rec = state.recommendation
                    if (rec != null) {
                        Spacer(Modifier.height(8.dp))
                        MonoFactRow("推荐模型", "${rec.model.shortName} · ${rec.quantization}", monoValue = false)
                        rec.estimatedMemoryBytes?.let { MonoFactRow("预估内存", fmtBytes(it)) }
                        rec.estimatedSpeed?.let { MonoFactRow("预估速度", it, monoValue = false) }

                        if (rec.reasons.isNotEmpty() || rec.fallbackReasons.isNotEmpty()) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = MonoDimens.rowHeightCompact)
                                    .monoPlainClickable(onClick = { reasonsOpen = !reasonsOpen }),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("推荐依据", style = MonoType.bodyMedium, color = c.fgSecondary, modifier = Modifier.weight(1f))
                                Icon(
                                    imageVector = if (reasonsOpen) MonoIcons.ChevronDown else MonoIcons.ChevronRight,
                                    contentDescription = null,
                                    tint = c.fgSecondary,
                                    modifier = Modifier.size(MonoDimens.iconSmall),
                                )
                            }
                            AnimatedVisibility(
                                visible = reasonsOpen,
                                enter = expandVertically(MonoMotion.expandSize) + fadeIn(MonoMotion.fast),
                                exit = shrinkVertically(MonoMotion.expandSize) + fadeOut(MonoMotion.fast),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    (rec.reasons + rec.fallbackReasons).forEach { reason ->
                                        Text(
                                            "·  $reason",
                                            style = MonoType.meta,
                                            color = c.fgSecondary,
                                            modifier = Modifier.fillMaxWidth().padding(vertical = MonoDimens.spaceXS),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Benchmark
                    Spacer(Modifier.height(8.dp))
                    val bm = state.benchmark
                    Row(
                        Modifier.fillMaxWidth().padding(top = MonoDimens.spaceM),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("CPU 基准测试", style = MonoType.bodyMedium, color = c.fg, modifier = Modifier.weight(1f))
                        MonoSecondaryButton(
                            text = if (bm.isRunning) "测试中" else "运行",
                            onClick = actions.onRunBenchmark,
                            enabled = !bm.isRunning && !state.synthesis.phase.isActive,
                            loading = bm.isRunning,
                        )
                    }
                    if (bm.isRunning) {
                        Spacer(Modifier.height(MonoDimens.spaceM))
                        MonoLinearProgress(progress = bm.progress, modifier = Modifier.fillMaxWidth())
                        bm.stage?.let {
                            Spacer(Modifier.height(MonoDimens.spaceS))
                            Text(it, style = MonoType.monoSmall, color = c.fgSecondary, maxLines = 1)
                        }
                    }
                    bm.error?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, style = MonoType.meta, color = c.danger)
                    }
                    if (!bm.isRunning && (bm.rtf != null || bm.summary != null || bm.peakMemoryBytes != null)) {
                        bm.rtf?.let { MonoFactRow("基准 RTF", UiFormat.rtf(it)) }
                        bm.framesPerSecond?.let { MonoFactRow("吞吐", String.format(Locale.US, "%.1f 帧/s", it)) }
                        bm.peakMemoryBytes?.let { MonoFactRow("峰值内存", fmtBytes(it)) }
                        bm.summary?.let {
                            Spacer(Modifier.height(MonoDimens.spaceS))
                            Text(it, style = MonoType.meta, color = c.fgSecondary)
                        }
                    }
                    }
                }
            }
        }
    }

    if (showCancelConfirm) {
        MonoConfirmDialog(
            title = "取消下载",
            message = "将清除已下载的部分文件，下次需要重新下载。",
            confirmText = "取消下载",
            dismissText = "保留进度",
            onConfirm = {
                actions.onCancelDownload()
                showCancelConfirm = false
            },
            onDismiss = { showCancelConfirm = false },
        )
    }
}

@Preview(name = "Models Dark", showBackground = true, backgroundColor = 0xFF000000, widthDp = 393, heightDp = 852)
@Composable
private fun ModelsDarkPreview() {
    MonoTheme(ThemeMode.DARK) {
        ModelManagerScreen(
            state = Audio8UiState(
                privacyAccepted = true,
                models = com.audio8.tts.ui.ModelStoreState(
                    light = com.audio8.tts.ui.LightModelState(status = LightModelStatus.READY, loaded = true),
                    quality = com.audio8.tts.ui.QualityModelState(
                        status = QualityModelStatus.DOWNLOADING,
                        downloadedBytes = 490_000_000L,
                        speedBytesPerSec = 8_400_000.0,
                        etaSeconds = 72L,
                        currentSource = "ModelScope",
                        currentFile = "model_0002.onnx",
                    ),
                ),
            ),
            actions = Audio8Actions(),
            onBack = {},
            onOpenSources = {},
        )
    }
}
