package com.audio8.tts.ui.settings

import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.audio8.tts.ui.components.monoClickable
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8AppInfo
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.ThemeMode
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.components.MonoFactRow
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoSectionHeader
import com.audio8.tts.ui.components.MonoSegmented
import com.audio8.tts.ui.components.MonoSettingRow
import com.audio8.tts.ui.components.MonoSheet
import com.audio8.tts.ui.components.MonoSwitch
import com.audio8.tts.ui.components.MonoTopBar
import com.audio8.tts.ui.components.monoPlainClickable
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoTheme
import com.audio8.tts.ui.theme.MonoType
import com.audio8.tts.ui.theme.MonoMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding

@Composable
fun SettingsScreen(
    state: Audio8UiState,
    actions: Audio8Actions,
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenStorage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current

    var tapCount by remember { mutableIntStateOf(0) }
    var lastTapMs by remember { mutableLongStateOf(0L) }
    var privacyVisible by remember { androidx.compose.runtime.mutableStateOf(false) }
    var licenseVisible by remember { androidx.compose.runtime.mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(tapCount) {
        if (tapCount > 0) {
            delay(2500L)
            tapCount = 0
        }
    }

    val onVersionTap = {
        if (state.advancedUnlocked) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            actions.onOpenAdvanced()
        } else {
            val now = System.currentTimeMillis()
            val next = if (now - lastTapMs > 2500L) 1 else tapCount + 1
            lastTapMs = now
            if (next >= Audio8AppInfo.TAPS_TO_UNLOCK) {
                tapCount = 0
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                actions.onUnlockAdvanced()
            } else {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                tapCount = next
            }
        }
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
        Column(Modifier.widthIn(max = MonoDimens.maxContentWidth).fillMaxSize()) {
            MonoTopBar(title = "设置", onBack = onBack)

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MonoDimens.pageHorizontal)
                    .padding(bottom = MonoDimens.spaceXL),
            ) {
                MonoSectionHeader("通用")
                Column(Modifier.fillMaxWidth().padding(vertical = MonoDimens.spaceS)) {
                    Text("外观", style = MonoType.bodyMedium, color = c.fg)
                    Spacer(Modifier.height(MonoDimens.spaceXS))
                    MonoSegmented(
                        options = listOf("跟随系统", "浅色", "深色"),
                        selectedIndex = ThemeMode.entries.indexOf(state.themeMode).coerceAtLeast(0),
                        onSelect = { idx -> actions.onThemeModeChange(ThemeMode.entries[idx]) },
                        compact = true,
                        modifier = Modifier.fillMaxWidth().selectableGroup(),
                    )
                }
                MonoSettingRow(
                    label = "仅 Wi-Fi 下载",
                    hairline = false,
                    trailing = {
                        MonoSwitch(state.wifiOnly, actions.onWifiOnlyChange, contentDescription = "仅 Wi-Fi 下载")
                    },
                )

                MonoSectionHeader("模型与隐私")
                MonoSettingRow(
                    label = "模型管理",
                    value = state.currentModel.shortName,
                    onClick = onOpenModels,
                    showChevron = true,
                )
                MonoSettingRow(
                    label = "存储空间",
                    value = state.storageUsage.totalBytes?.let { UiFormat.bytes(it) },
                    onClick = onOpenStorage,
                    showChevron = true,
                )
                MonoSettingRow(
                    label = "隐私说明",
                    onClick = { privacyVisible = true },
                    showChevron = true,
                    hairline = false,
                )

                com.audio8.tts.ui.update.UpdateSettingsSection(
                    update = state.update,
                    actions = actions,
                )

                if (state.advancedUnlocked) {
                    MonoSectionHeader("引擎")
                        MonoSettingRow(
                        label = "高级参数",
                        value = if (state.pendingReload) "待重载" else null,
                        onClick = { actions.onOpenAdvanced() },
                        showChevron = true,
                    )
                }

                MonoSectionHeader("关于")
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MonoDimens.rowHeight)
                        .monoClickable(shape = RoundedCornerShape(MonoDimens.radiusControl), pressOverlay = false, scaleOnPress = 0.99f, onClickLabel = "版本号", onClick = onVersionTap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("版本", style = MonoType.bodyMedium, color = c.fg, modifier = Modifier.weight(1f))
                    Text(
                        Audio8AppInfo.VERSION_NAME,
                        style = MonoType.mono,
                        color = c.fgSecondary,
                        maxLines = 1,
                    )
                    AnimatedVisibility(
                        visible = !state.advancedUnlocked && tapCount > 0,
                        enter = fadeIn(MonoMotion.fast) + expandHorizontally(MonoMotion.expandSize),
                        exit = fadeOut(MonoMotion.fast) + shrinkHorizontally(MonoMotion.expandSize),
                    ) {
                        Row(
                            Modifier.padding(start = MonoDimens.spaceM),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            repeat(Audio8AppInfo.TAPS_TO_UNLOCK) { i ->
                                val dotColor by animateColorAsState(
                                    targetValue = if (i < tapCount) c.fg else c.tonalStrong,
                                    animationSpec = MonoMotion.fastColor,
                                    label = "unlockDot$i",
                                )
                                Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                            }
                        }
                    }
                    Spacer(Modifier.width(MonoDimens.spaceS))
                }
                MonoFactRow("0.1B 许可", "Community License v1.0", monoValue = false, valueColor = c.fgSecondary)
                MonoFactRow("0.6B 许可", "Apache 2.0", monoValue = false, valueColor = c.fgSecondary)
                MonoSettingRow(
                    label = "许可详情",
                    onClick = { licenseVisible = true },
                    showChevron = true,
                    hairline = false,
                )
            }
        }
    }

    if (privacyVisible) {
        PrivacyFullSheet(onDismiss = { privacyVisible = false })
    }
    if (licenseVisible) {
        LicenseSheet(onDismiss = { licenseVisible = false })
    }
}

@Composable
private fun LicenseSheet(onDismiss: () -> Unit) {
    val c = LocalMonoColors.current
    val context = LocalContext.current
    val text by produceState(initialValue = "", context) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open("licenses/Audio8-Community-License-v1.0.txt")
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
            }.getOrDefault("（未能读取许可文件）")
        }
    }
    MonoSheet(title = "许可详情", onDismiss = onDismiss) {
        Text("0.1B 模型权重", style = MonoType.label, color = c.fg)
        Text("Audio8 Community License v1.0（非 Apache，非商业使用社区许可）", style = MonoType.meta, color = c.fgSecondary, modifier = Modifier.padding(top = 2.dp, bottom = 12.dp))
        SelectionContainer {
            Text(
                text,
                style = MonoType.monoSmall,
                color = c.fgSecondary,
            )
        }
        Spacer(Modifier.height(MonoDimens.spaceL))

        Text("0.6B 模型权重", style = MonoType.label, color = c.fg)
        Text("Apache License 2.0", style = MonoType.meta, color = c.fgSecondary, modifier = Modifier.padding(top = 2.dp))
    }
}

@Preview(name = "Settings Light", showBackground = true, widthDp = 393, heightDp = 852)
@Composable
private fun SettingsLightPreview() {
    MonoTheme(ThemeMode.LIGHT) {
        SettingsScreen(
            state = Audio8UiState(
                privacyAccepted = true,
                advancedUnlocked = true,
                pendingReload = true,
                storageUsage = com.audio8.tts.ui.StorageUsage(totalBytes = 932_000_000L),
            ),
            actions = Audio8Actions(),
            onBack = {},
            onOpenModels = {},
            onOpenStorage = {},
        )
    }
}

@Preview(name = "Settings Dark", showBackground = true, backgroundColor = 0xFF000000, widthDp = 393, heightDp = 852)
@Composable
private fun SettingsDarkPreview() {
    MonoTheme(ThemeMode.DARK) {
        SettingsScreen(
            state = Audio8UiState(privacyAccepted = true, themeMode = ThemeMode.DARK),
            actions = Audio8Actions(),
            onBack = {},
            onOpenModels = {},
            onOpenStorage = {},
        )
    }
}
