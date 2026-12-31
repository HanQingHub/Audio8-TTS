package com.audio8.tts.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Monochrome design tokens. Black, white and grey-alpha only; [danger] is the single
 * exception and is restricted to inline errors and destructive confirmations (< 1% of pixels).
 */
@Immutable
data class MonoColors(
    val isDark: Boolean,
    val bg: Color,
    val surface: Color,
    val surfacePressed: Color,
    val fg: Color,
    val fgSecondary: Color,
    val fgTertiary: Color,
    val hairline: Color,
    val hairlineStrong: Color,
    val track: Color,
    val pressed: Color,
    val danger: Color,
    val onDanger: Color,
    val scrim: Color,
)

val DarkMonoColors = MonoColors(
    isDark = true,
    bg = Color(0xFF000000),
    surface = Color(0xFF121212),
    surfacePressed = Color(0xFF1C1C1C),
    fg = Color(0xFFF5F5F5),
    fgSecondary = Color(0xFF8E8E8E),
    fgTertiary = Color(0xFF575757),
    hairline = Color(0x24FFFFFF),
    hairlineStrong = Color(0x47FFFFFF),
    track = Color(0xFF262626),
    pressed = Color(0x14FFFFFF),
    danger = Color(0xFFE5484D),
    onDanger = Color(0xFFFFFFFF),
    scrim = Color(0xA6000000),
)

val LightMonoColors = MonoColors(
    isDark = false,
    bg = Color(0xFFFFFFFF),
    surface = Color(0xFFF6F6F6),
    surfacePressed = Color(0xFFEAEAEA),
    fg = Color(0xFF0A0A0A),
    fgSecondary = Color(0xFF666666),
    fgTertiary = Color(0xFFA0A0A0),
    hairline = Color(0x1F000000),
    hairlineStrong = Color(0x3D000000),
    track = Color(0xFFE4E4E4),
    pressed = Color(0x0D000000),
    danger = Color(0xFFD93025),
    onDanger = Color(0xFFFFFFFF),
    scrim = Color(0x66000000),
)

val LocalMonoColors = staticCompositionLocalOf { DarkMonoColors }
