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

object MonoDimens {
    val pageHorizontal: Dp = 20.dp
    val maxContentWidth: Dp = 600.dp
    val radiusControl: Dp = 24.dp
    val radiusSmall: Dp = 14.dp
    val radiusSheet: Dp = 32.dp
    val touchMin: Dp = 48.dp
    val topBarHeight: Dp = 56.dp
    val bottomNavHeight: Dp = 56.dp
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
