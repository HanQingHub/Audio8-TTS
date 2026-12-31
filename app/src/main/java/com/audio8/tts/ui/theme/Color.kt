package com.audio8.tts.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Monochrome design tokens. Soft tonal surfaces (`surface`, `surfacePressed`, `track`, `pressed`)
 * replace hard 1dp box outlines; hairlines stay very faint for the rare remaining separators.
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
) {
    /** Subtle borderless fill for pills, chips, icon circles and containers. */
    val tonal: Color get() = fg.copy(alpha = if (isDark) 0.075f else 0.06f)

    /** Stronger borderless fill for active/pressed tonal pills. */
    val tonalStrong: Color get() = fg.copy(alpha = if (isDark) 0.13f else 0.11f)
}

val DarkMonoColors = MonoColors(
    isDark = true,
    bg = Color(0xFF080809),
    surface = Color(0xFF161619),
    surfacePressed = Color(0xFF222226),
    fg = Color(0xFFF5F5F7),
    fgSecondary = Color(0xFF9E9EA6),
    fgTertiary = Color(0xFF62626A),
    hairline = Color(0x14FFFFFF),
    hairlineStrong = Color(0x29FFFFFF),
    track = Color(0x1FFFFFFF),
    pressed = Color(0x1AFFFFFF),
    danger = Color(0xFFFF6B66),
    onDanger = Color(0xFFFFFFFF),
    scrim = Color(0xB3000000),
)

val LightMonoColors = MonoColors(
    isDark = false,
    bg = Color(0xFFFFFFFF),
    surface = Color(0xFFF4F4F6),
    surfacePressed = Color(0xFFE9E9EE),
    fg = Color(0xFF101012),
    fgSecondary = Color(0xFF64646C),
    fgTertiary = Color(0xFFA2A2AA),
    hairline = Color(0x10000000),
    hairlineStrong = Color(0x22000000),
    track = Color(0x12000000),
    pressed = Color(0x0F000000),
    danger = Color(0xFFD93831),
    onDanger = Color(0xFFFFFFFF),
    scrim = Color(0x5C000000),
)

val LocalMonoColors = staticCompositionLocalOf { DarkMonoColors }
