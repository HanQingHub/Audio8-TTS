package com.audio8.tts.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * One type ramp for the whole app.
 *
 * - Family: SansSerif for interface copy; Monospace with tabular figures for numeric readouts only.
 * - Weights: Normal (400) / Medium (500) / SemiBold (600).
 * - Sizes: 12 · 14 · 16 · 20 · 28 · 36 sp — letter spacing is always 0.
 *
 * Every piece of text must use one of these tokens as-is; never override fontSize or lineHeight
 * at a call site.
 */
object MonoType {
    private const val TABULAR = "tnum"

    private fun sansStyle(weight: FontWeight, size: Int, lineHeight: Int) = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = lineHeight.sp,
        letterSpacing = 0.sp,
    )

    private fun monoStyle(weight: FontWeight, size: Int, lineHeight: Int) = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = lineHeight.sp,
        letterSpacing = 0.sp,
        fontFeatureSettings = TABULAR,
    )

    // ── Sans interface ramp ─────────────────────────────────────────────────
    /** 28 sp · SemiBold — large page titles (音色 / 历史) and brand. */
    val title = sansStyle(FontWeight.SemiBold, 28, 34)

    /** 20 sp · SemiBold — sheets, dialogs and standard top-bar titles. */
    val headline = sansStyle(FontWeight.SemiBold, 20, 26)

    /** 16 sp · Normal — prose, editor and text-field content. */
    val body = sansStyle(FontWeight.Normal, 16, 24)

    /** 16 sp · Medium — row titles, emphasized body copy, selector values. */
    val bodyMedium = sansStyle(FontWeight.Medium, 16, 24)

    /** 16 sp · SemiBold — buttons, bottom navigation, regular segmented controls. */
    val button = sansStyle(FontWeight.SemiBold, 16, 24)

    /** 14 sp · Medium — section headers, chips, compact segmented controls, trailing values. */
    val label = sansStyle(FontWeight.Medium, 14, 20)

    /** 12 sp · Normal — captions, row subtitles, timestamps. */
    val meta = sansStyle(FontWeight.Normal, 12, 18)

    // ── Monospace numeric ramp (tabular figures) ────────────────────────────
    /** 14 sp · Normal — inline numeric values (bytes, version, counts). */
    val mono = monoStyle(FontWeight.Normal, 14, 20)

    /** 16 sp · Medium — value pills, numeric badges, sizes in cards. */
    val monoValue = monoStyle(FontWeight.Medium, 16, 24)

    /** 12 sp · Normal — small numeric meta (indices, pills, markers). */
    val monoSmall = monoStyle(FontWeight.Normal, 12, 18)

    /** 28 sp · Medium — secondary numeric display (update version, download percent). */
    val monoTitle = monoStyle(FontWeight.Medium, 28, 34)

    /** 36 sp · Medium — primary numeric display (recording clock, current version). */
    val monoDisplay = monoStyle(FontWeight.Medium, 36, 44)
}
