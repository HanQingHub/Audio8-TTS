package com.audio8.tts.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.PlaybackTarget
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoType

/**
 * Global floating mini playback strip. Rendered by Audio8Root whenever audio is audible
 * outside the inline controls that already display its stop/play state.
 */
@Composable
fun MonoMiniPlayer(
    state: Audio8UiState,
    actions: Audio8Actions,
    onOpenContext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.playback.isPlaying) return
    val c = LocalMonoColors.current
    val pb = state.playback
    val title = when (pb.target) {
        PlaybackTarget.RESULT -> state.synthesis.result?.text?.takeIf { it.isNotBlank() } ?: "合成结果"
        PlaybackTarget.HISTORY -> state.history.firstOrNull { it.id == pb.itemId }?.text ?: "历史音频"
        PlaybackTarget.VOICE_REFERENCE -> state.voices.firstOrNull { it.id == pb.itemId }?.displayName ?: "音色参考"
        PlaybackTarget.CLONE_REFERENCE -> state.clone.audio.displayName ?: "参考音频"
        PlaybackTarget.NONE -> return
    }

    val stopPlayback: () -> Unit = {
        when (pb.target) {
            PlaybackTarget.RESULT -> actions.onToggleResultPlayback()
            PlaybackTarget.HISTORY -> pb.itemId?.let { actions.onToggleHistoryPlayback(it) }
            PlaybackTarget.VOICE_REFERENCE -> pb.itemId?.let { actions.onToggleVoicePreview(it) }
            PlaybackTarget.CLONE_REFERENCE -> actions.onToggleClonePreview()
            PlaybackTarget.NONE -> Unit
        }
    }

    val progress = rememberSmoothProgress(true, pb.positionMs, pb.durationMs)
    val shape = CircleShape

    Column(
        modifier
            .fillMaxWidth()
            .shadow(14.dp, shape, clip = false)
            .clip(shape)
            .background(c.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(MonoDimens.rowHeightCompact)
                .padding(start = MonoDimens.spaceL, end = MonoDimens.spaceS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .height(MonoDimens.rowHeightCompact)
                    .monoPlainClickable(onClickLabel = "查看正在播放的内容", onClick = onOpenContext),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MonoEqualizerBars(active = true, color = c.fg, barCount = 4)
                Spacer(Modifier.width(MonoDimens.spaceM))
                Text(
                    text = title,
                    style = MonoType.bodyMedium,
                    color = c.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(MonoDimens.spaceM))
                Text(
                    text = "${UiFormat.clock(pb.positionMs)}/${UiFormat.clock(pb.durationMs)}",
                    style = MonoType.monoSmall,
                    color = c.fgSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            MonoIconButton(
                icon = MonoIcons.Stop,
                contentDescription = "停止播放",
                onClick = stopPlayback,
                filled = true,
            )
        }
        MonoLinearProgress(
            progress = progress(),
            modifier = Modifier.padding(horizontal = MonoDimens.pageHorizontal).padding(bottom = MonoDimens.spaceXS),
            color = c.fg,
            trackColor = Color.Transparent,
            height = 2.dp,
        )
    }
}
