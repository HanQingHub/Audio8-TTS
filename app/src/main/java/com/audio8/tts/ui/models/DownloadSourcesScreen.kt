@file:OptIn(ExperimentalFoundationApi::class)

package com.audio8.tts.ui.models

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.DownloadSource
import com.audio8.tts.ui.ThemeMode
import com.audio8.tts.ui.components.MonoConfirmDialog
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.components.MonoIconButton
import com.audio8.tts.ui.components.MonoIcons
import com.audio8.tts.ui.components.MonoTextButton
import com.audio8.tts.ui.components.MonoSecondaryButton
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.audio8.tts.ui.components.MonoTopBar
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoTheme
import com.audio8.tts.ui.theme.MonoType
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding

@Composable
fun DownloadSourcesScreen(
    state: Audio8UiState,
    actions: Audio8Actions,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    var confirmReset by remember { mutableStateOf(false) }
    val sources = state.downloads.sources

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
        Column(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
            MonoTopBar(title = "下载源顺序", onBack = onBack)

            LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp)) {
                itemsIndexed(sources, key = { _, s -> s.id }) { idx, src ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .animateItem()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            String.format(java.util.Locale.US, "%02d", idx + 1),
                            style = MonoType.monoSmall,
                            color = c.fgTertiary,
                            modifier = Modifier.width(34.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(src.displayName, style = MonoType.body, color = c.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (state.downloads.activeSourceId == src.id) {
                                    Spacer(Modifier.width(8.dp))
                                    Box(
                                        Modifier.size(5.dp).clip(CircleShape).background(c.fg)
                                            .semantics { contentDescription = "当前使用源" },
                                    )
                                }
                            }
                            val sub = src.detail.ifBlank {
                                runCatching { Uri.parse(src.url).host.orEmpty() }.getOrDefault("")
                            }
                            if (sub.isNotEmpty()) {
                                Text(sub, style = MonoType.monoSmall, color = c.fgSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        MonoIconButton(
                            icon = MonoIcons.ArrowUp,
                            contentDescription = "上移 ${src.displayName}",
                            onClick = { actions.onMoveDownloadSource(src.id, true) },
                            enabled = idx > 0,
                            tint = c.fgSecondary,
                            iconSize = 17.dp,
                            size = 38.dp,
                            filled = true,
                        )
                        Spacer(Modifier.width(4.dp))
                        MonoIconButton(
                            icon = MonoIcons.ArrowDown,
                            contentDescription = "下移 ${src.displayName}",
                            onClick = { actions.onMoveDownloadSource(src.id, false) },
                            enabled = idx < sources.lastIndex,
                            tint = c.fgSecondary,
                            iconSize = 17.dp,
                            size = 38.dp,
                            filled = true,
                        )
                    }
                }
            }

            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    MonoSecondaryButton("恢复默认顺序", onClick = { confirmReset = true }, minHeight = 44.dp)
                }
            }
        }
    }

    if (confirmReset) {
        MonoConfirmDialog(
            title = "恢复默认顺序",
            message = "下载源优先级将恢复为初始顺序。",
            confirmText = "恢复",
            onConfirm = {
                actions.onResetDownloadSources()
                confirmReset = false
            },
            onDismiss = { confirmReset = false },
        )
    }
}

@Preview(name = "Sources Light", showBackground = true, widthDp = 393, heightDp = 852)
@Composable
private fun SourcesPreview() {
    MonoTheme(ThemeMode.LIGHT) {
        DownloadSourcesScreen(
            state = Audio8UiState(
                privacyAccepted = true,
                downloads = com.audio8.tts.ui.DownloadSourcesState(
                    sources = listOf(
                        DownloadSource("ms", "ModelScope", detail = "modelscope.cn", url = "https://modelscope.cn", isPrimary = true),
                        DownloadSource("hf", "Hugging Face", detail = "huggingface.co", url = "https://huggingface.co"),
                    ),
                    activeSourceId = "ms",
                ),
            ),
            actions = Audio8Actions(),
            onBack = {},
        )
    }
}
