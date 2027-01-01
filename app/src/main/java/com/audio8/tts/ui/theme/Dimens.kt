package com.audio8.tts.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared geometry for the whole UI. Screens and components reference these tokens instead of
 * inventing one-off dp values, so spacing, corners, controls and icons stay in step.
 */
object MonoDimens {
    // ── Layout ──────────────────────────────────────────────────────────────
    val pageHorizontal: Dp = 20.dp
    val maxContentWidth: Dp = 600.dp
    val topBarHeight: Dp = 56.dp
    val bottomNavHeight: Dp = 56.dp

    // ── Spacing (4 dp rhythm) ───────────────────────────────────────────────
    val spaceXS: Dp = 4.dp
    val spaceS: Dp = 8.dp
    val spaceM: Dp = 12.dp
    val spaceL: Dp = 16.dp
    val spaceXL: Dp = 24.dp
    val sectionTop: Dp = 24.dp
    val sectionBottom: Dp = 8.dp

    // ── Shape (rounded-only ladder, no right angles) ────────────────────────
    val radiusSmall: Dp = 16.dp
    val radiusControl: Dp = 24.dp
    val radiusCard: Dp = 28.dp
    val radiusSheet: Dp = 32.dp

    // ── Controls & rows ─────────────────────────────────────────────────────
    val touchMin: Dp = 48.dp
    val buttonHeight: Dp = 52.dp
    val controlCompact: Dp = 40.dp
    val rowHeight: Dp = 56.dp
    val rowHeightCompact: Dp = 52.dp
    val listRowHeight: Dp = 72.dp
    val sheetRowHeight: Dp = 64.dp
    val listRowInset: Dp = 8.dp
    val listRowStart: Dp = 12.dp
    val listRowEnd: Dp = 4.dp

    // ── Icons ───────────────────────────────────────────────────────────────
    val iconButton: Dp = 44.dp
    val iconButtonSmall: Dp = 36.dp
    val icon: Dp = 20.dp
    val iconSmall: Dp = 16.dp
    val iconLarge: Dp = 24.dp
}

/** Centers page content within 600 dp on tablets / wide screens; edge-to-edge below that. */
@Composable
fun MonoWidthContainer(
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.TopCenter,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.fillMaxWidth(), contentAlignment = contentAlignment) {
        Box(
            Modifier.widthIn(max = MonoDimens.maxContentWidth).fillMaxWidth(),
            contentAlignment = contentAlignment,
            content = content,
        )
    }
}
