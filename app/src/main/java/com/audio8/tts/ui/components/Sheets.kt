@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.audio8.tts.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoType

@Composable
fun MonoSheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    scrollable: Boolean = true,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalMonoColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        sheetState = sheetState,
        containerColor = c.surface,
        contentColor = c.fg,
        scrimColor = c.scrim,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = MonoDimens.radiusSheet, topEnd = MonoDimens.radiusSheet),
        dragHandle = {
            Box(
                Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .width(32.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(c.fg.copy(alpha = 0.20f)),
                )
            }
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MonoDimens.rowHeight)
                    .padding(start = MonoDimens.pageHorizontal, end = MonoDimens.spaceS),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MonoType.headline,
                    color = c.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (actions != null) {
                    actions()
                } else {
                    MonoIconButton(MonoIcons.Close, "关闭", onDismiss, tint = c.fgSecondary)
                }
            }
            Spacer(Modifier.height(4.dp))
            if (scrollable) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = MonoDimens.pageHorizontal)
                        .padding(bottom = MonoDimens.spaceXL),
                    content = content,
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MonoDimens.pageHorizontal)
                        .padding(bottom = MonoDimens.spaceXL),
                    content = content,
                )
            }
        }
    }
}

@Composable
fun MonoFactRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    monoValue: Boolean = true,
    valueColor: androidx.compose.ui.graphics.Color = LocalMonoColors.current.fg,
    hairline: Boolean = false,
) {
    val c = LocalMonoColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (hairline) Modifier.monoBottomBorder(c.hairline) else Modifier)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MonoType.label, color = c.fgSecondary, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        Text(
            text = value,
            style = if (monoValue) MonoType.mono else MonoType.label,
            color = valueColor,
            modifier = Modifier.weight(1.4f),
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
    }
}

@Composable
fun MonoInfoSheet(
    title: String,
    body: String,
    onDismiss: () -> Unit,
    footnote: String? = null,
) {
    val c = LocalMonoColors.current
    MonoSheet(title = title, onDismiss = onDismiss) {
        SelectionContainer {
            Column {
                Text(body, style = MonoType.body, color = c.fg)
                if (!footnote.isNullOrBlank()) {
                    Spacer(Modifier.height(MonoDimens.spaceL))
                    Text(footnote, style = MonoType.meta, color = c.fgSecondary)
                }
            }
        }
    }
}
