package com.audio8.tts.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audio8.tts.ui.components.MonoHairline
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoType

/**
 * Renders a GitHub release body (the small markdown subset used by our release notes) in the
 * monochrome design language: section headings, hairline rules, dash bullets, `code` spans and
 * **emphasis**. Unknown syntax is shown verbatim rather than guessed at.
 */
@Composable
fun UpdateNotesView(notes: String?, modifier: Modifier = Modifier) {
    val c = LocalMonoColors.current
    val blocks = remember(notes) { parseNoteBlocks(notes.orEmpty()) }
    if (blocks.isEmpty()) {
        Text("该版本没有附带更新说明。", style = MonoType.meta, color = c.fgSecondary, modifier = modifier)
        return
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (block in blocks) {
            when (block) {
                is NoteBlock.Heading -> Text(
                    text = block.text,
                    style = when (block.level) {
                        1 -> MonoType.headline
                        2 -> MonoType.bodyMedium
                        else -> MonoType.label
                    },
                    color = c.fg,
                )
                is NoteBlock.Bullet -> Row(Modifier.fillMaxWidth()) {
                    Text(
                        text = block.marker,
                        style = MonoType.meta.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 19.sp),
                        color = c.fgTertiary,
                        modifier = Modifier.width(16.dp).padding(top = 1.dp),
                    )
                    Text(
                        text = inlineMarkdown(block.text, c.surfacePressed, c.fg),
                        style = MonoType.meta.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
                        color = c.fgSecondary,
                        modifier = Modifier.weight(1f),
                    )
                }
                is NoteBlock.Paragraph -> Text(
                    text = inlineMarkdown(block.text, c.surfacePressed, c.fg),
                    style = MonoType.meta.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
                    color = c.fgSecondary,
                )
                NoteBlock.Rule -> MonoHairline(Modifier.padding(vertical = 2.dp))
            }
        }
    }
}

private sealed interface NoteBlock {
    data class Heading(val level: Int, val text: String) : NoteBlock
    data class Bullet(val marker: String, val text: String) : NoteBlock
    data class Paragraph(val text: String) : NoteBlock
    object Rule : NoteBlock
}

private val ORDERED_BULLET = Regex("^(\\d+\\.)\\s+(.*)$")

private fun parseNoteBlocks(notes: String): List<NoteBlock> {
    val blocks = mutableListOf<NoteBlock>()
    for (raw in notes.replace("\r\n", "\n").split('\n')) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        val ordered = ORDERED_BULLET.find(line)
        when {
            line == "---" || line == "***" || line == "___" -> blocks.add(NoteBlock.Rule)
            line.startsWith("### ") -> blocks.add(NoteBlock.Heading(3, line.removePrefix("### ").trim()))
            line.startsWith("## ") -> blocks.add(NoteBlock.Heading(2, line.removePrefix("## ").trim()))
            line.startsWith("# ") -> blocks.add(NoteBlock.Heading(1, line.removePrefix("# ").trim()))
            line.startsWith("- ") || line.startsWith("* ") -> blocks.add(NoteBlock.Bullet("·", line.substring(2).trim()))
            ordered != null -> blocks.add(NoteBlock.Bullet(ordered.groupValues[1], ordered.groupValues[2].trim()))
            else -> blocks.add(NoteBlock.Paragraph(line))
        }
    }
    return blocks
}

/** Handles `**bold**` and backtick code spans; everything else stays literal. */
internal fun inlineMarkdown(text: String, codeBackground: Color, codeColor: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text.substring(i + 2, end)) }
                    i = end + 2
                } else {
                    append("**")
                    i += 2
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = codeColor,
                            background = codeBackground,
                        ),
                    ) { append(text.substring(i + 1, end)) }
                    i = end + 1
                } else {
                    append('`')
                    i++
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}
