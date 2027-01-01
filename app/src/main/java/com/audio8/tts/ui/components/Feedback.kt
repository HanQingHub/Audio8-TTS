package com.audio8.tts.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.draw.shadow
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.UiMessage
import com.audio8.tts.ui.UiMessageAction
import com.audio8.tts.ui.UiMessageKind
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoMotion
import com.audio8.tts.ui.theme.MonoType
import com.audio8.tts.ui.theme.MonoWidthContainer
import kotlinx.coroutines.delay

/**
 * Top narrow bar below status bar. Only WARNING and ERROR surface globally; SUCCESS and INFO
 * are reflected in-place in lists, buttons and panels ("success does not interrupt").
 */
@Composable
fun GlobalMessageHost(
    state: Audio8UiState,
    actions: Audio8Actions,
    onOpenModels: () -> Unit,
    onOpenClone: () -> Unit,
) {
    val active = state.message?.takeIf {
        it.kind == UiMessageKind.WARNING || it.kind == UiMessageKind.ERROR
    }
    var lastShown by remember { mutableStateOf<UiMessage?>(active) }
    if (active != null) lastShown = active

    LaunchedEffect(active?.id) {
        val m = active ?: return@LaunchedEffect
        delay(if (m.kind == UiMessageKind.ERROR) 6000L else 4500L)
        actions.onDismissMessage(m.id)
    }

    AnimatedVisibility(
        visible = active != null,
        enter = expandVertically(MonoMotion.expandSize) + slideInVertically(MonoMotion.slideOffset) { -it / 2 } + fadeIn(MonoMotion.crossfade),
        exit = shrinkVertically(MonoMotion.expandSize) + slideOutVertically(MonoMotion.exitOffset) { -it / 3 } + fadeOut(MonoMotion.exit),
    ) {
        val m = lastShown ?: return@AnimatedVisibility
        val c = LocalMonoColors.current
        var expanded by remember(m.id) { mutableStateOf(false) }
        val hasAction = m.action != UiMessageAction.NONE && !m.actionLabel.isNullOrBlank()

        Box(Modifier.fillMaxWidth().padding(horizontal = MonoDimens.pageHorizontal).padding(vertical = MonoDimens.spaceXS)) {
            MonoWidthContainer {
                val bubbleShape = RoundedCornerShape(MonoDimens.radiusCard)
                Row(
                    modifier = Modifier
                        .shadow(12.dp, bubbleShape, clip = false)
                        .clip(bubbleShape)
                        .background(c.surface)
                        .padding(start = MonoDimens.spaceL, end = MonoDimens.spaceXS),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonoPulseDot(
                        pulsing = m.kind == UiMessageKind.ERROR,
                        color = if (m.kind == UiMessageKind.ERROR) c.danger else c.fg,
                        coreSize = 6.dp,
                    )
                    Spacer(Modifier.width(MonoDimens.spaceM))
                    Text(
                        text = m.text,
                        style = MonoType.label,
                        color = c.fg,
                        maxLines = if (expanded) 8 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .clickable(enabled = m.text.length > 18) { expanded = !expanded }
                            .padding(vertical = MonoDimens.spaceM),
                    )
                    if (hasAction) {
                        Spacer(Modifier.width(MonoDimens.spaceXS))
                        MonoTextButton(
                            text = m.actionLabel.orEmpty(),
                            onClick = {
                                when (m.action) {
                                    UiMessageAction.RETRY_SYNTHESIS -> actions.onSynthesize()
                                    UiMessageAction.OPEN_MODELS -> onOpenModels()
                                    UiMessageAction.OPEN_CLONE -> onOpenClone()
                                    UiMessageAction.RELOAD_ENGINE -> actions.onReloadEngine()
                                    UiMessageAction.NONE -> Unit
                                }
                                actions.onDismissMessage(m.id)
                            },
                        )
                    }
                    MonoIconButton(
                        icon = MonoIcons.Close,
                        contentDescription = "关闭提示",
                        onClick = { actions.onDismissMessage(m.id) },
                        tint = c.fgSecondary,
                        iconSize = MonoDimens.iconSmall,
                        size = MonoDimens.iconButtonSmall,
                    )
                }
            }
        }
    }
}
