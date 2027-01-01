package com.audio8.tts.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import kotlin.math.sin
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audio8.tts.ui.Audio8AppInfo
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.ThemeMode
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoPrimaryButton
import com.audio8.tts.ui.components.MonoSheet
import com.audio8.tts.ui.components.MonoTextButton
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoTheme
import com.audio8.tts.ui.theme.MonoType

val PRIVACY_FACTS: List<String> = listOf(
    "合成与克隆在本机离线完成，不需要账号。",
    "文本、参考音频与生成音频不上传、不收集。",
    "麦克风仅在你录音时请求与使用。",
    "联网仅用于你主动下载 0.6B 模型（完成后本机 SHA-256 校验）。",
)

val PRIVACY_FULL_FACTS: List<String> = PRIVACY_FACTS + listOf(
    "无账号、无遥测；导出与分享仅在你主动操作时通过系统选择器或分享面板进行。",
)

@Composable
fun BrandWaveMark(modifier: Modifier = Modifier) {
    val c = LocalMonoColors.current
    val heights = floatArrayOf(0.24f, 0.46f, 0.82f, 0.50f, 1.0f, 0.50f, 0.82f, 0.46f, 0.24f)
    val tr = rememberInfiniteTransition(label = "brandWave")
    val phase by tr.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2.0).toFloat(),
        animationSpec = infiniteRepeatable(tween(3600, easing = LinearEasing)),
        label = "brandWavePhase",
    )
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val step = w / (heights.size + 1)
        val barW = 2.6.dp.toPx()
        heights.forEachIndexed { i, f ->
            val x = step * (i + 1)
            val breathe = 0.82f + 0.18f * sin(phase - i * 0.42f)
            val bh = (h * f * breathe).coerceAtLeast(barW)
            drawLine(
                color = c.fg,
                start = Offset(x, (h - bh) / 2f),
                end = Offset(x, (h + bh) / 2f),
                strokeWidth = barW,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
fun PrivacyGate(
    onAccept: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    var showDetail by rememberSaveable { mutableStateOf(false) }

    Box(
        modifier = modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = MonoDimens.maxContentWidth)
                .fillMaxWidth()
                .fillMaxSize()
                .padding(horizontal = MonoDimens.pageHorizontal)
                .padding(top = 48.dp, bottom = MonoDimens.pageHorizontal),
        ) {
            BrandWaveMark(Modifier.size(width = 72.dp, height = 46.dp))
            Spacer(Modifier.height(MonoDimens.spaceXL))
            Text("声息 Audio8", style = MonoType.title, color = c.fg, maxLines = 1)
            Spacer(Modifier.height(MonoDimens.spaceS))
            Text("你的声音，留在本机。", style = MonoType.body, color = c.fgSecondary)

            Spacer(Modifier.height(MonoDimens.spaceXL))
            PRIVACY_FACTS.forEachIndexed { idx, fact ->
                Row(Modifier.fillMaxWidth().padding(vertical = MonoDimens.spaceL)) {
                    Text(
                        String.format(java.util.Locale.US, "%02d", idx + 1),
                        style = MonoType.monoSmall,
                        color = c.fgTertiary,
                        modifier = Modifier.width(32.dp).padding(top = 3.dp),
                    )
                    Text(
                        fact,
                        style = MonoType.body,
                        color = c.fg,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(Modifier.weight(1f))
            Row(
                Modifier.fillMaxWidth().padding(bottom = MonoDimens.spaceXS),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
            ) {
                MonoTextButton("详细隐私说明", onClick = { showDetail = true }, color = c.fgSecondary)
            }
            MonoPrimaryButton(
                text = "同意并继续",
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onAccept()
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (showDetail) {
        PrivacyFullSheet(onDismiss = { showDetail = false })
    }
}

@Composable
fun PrivacyFullSheet(onDismiss: () -> Unit) {
    val c = LocalMonoColors.current
    MonoSheet(title = "隐私说明", onDismiss = onDismiss) {
        PRIVACY_FULL_FACTS.forEachIndexed { idx, fact ->
            Row(Modifier.fillMaxWidth().padding(vertical = MonoDimens.spaceL)) {
                Text(
                    String.format(java.util.Locale.US, "%02d", idx + 1),
                    style = MonoType.monoSmall,
                    color = c.fgTertiary,
                    modifier = Modifier.width(32.dp).padding(top = 3.dp),
                )
                SelectionContainer {
                    Text(fact, style = MonoType.body, color = c.fg)
                }
            }
        }
        Spacer(Modifier.height(MonoDimens.spaceL))
        Text(
            "版本 ${Audio8AppInfo.VERSION_NAME} (${Audio8AppInfo.VERSION_CODE})",
            style = MonoType.monoSmall,
            color = c.fgTertiary,
        )
    }
}

@Preview(name = "Privacy Gate Dark", showBackground = true, backgroundColor = 0xFF000000, widthDp = 393, heightDp = 852)
@Composable
private fun PrivacyGateDarkPreview() {
    MonoTheme(ThemeMode.DARK) { PrivacyGate(onAccept = {}) }
}

@Preview(name = "Privacy Gate Light", showBackground = true, widthDp = 393, heightDp = 852)
@Composable
private fun PrivacyGateLightPreview() {
    MonoTheme(ThemeMode.LIGHT) { PrivacyGate(onAccept = {}) }
}
