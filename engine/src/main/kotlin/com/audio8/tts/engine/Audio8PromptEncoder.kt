package com.audio8.tts.engine

import java.util.regex.Pattern

/**
 * Audio8-TTS 的 Prompt 构造器：把参考音频的文本/语义码与目标文本拼成 11 行 token 矩阵。
 *
 * 行为与官方 `arktts_runtime.prompt.PromptBuilder` 对齐：
 * - 文本清理（去控制/格式字符、CJK 间换行折叠、空白归一化）；
 * - 参考文本缺少 `<|speaker:N|>` 时自动补 `<|speaker:0|>`；
 * - 每个 Prompt 片段单独 encode 后再拼接，不把整串 Prompt 一起 encode；
 * - 第 0 行是 文本 token + 语义 token（referenceCodes[0] + semanticBeginId）+ 后缀 token；
 *   第 1..numCodebooks 行在语义帧区间原样填入 referenceCodes[0..numCodebooks-1]，其余为 0。
 */
class Audio8PromptEncoder(
    private val tokenizer: Audio8Tokenizer,
    val semanticBeginId: Int,
    val numCodebooks: Int = 10,
) : PromptEncoder {

    init {
        require(numCodebooks > 0) { "numCodebooks must be positive, got $numCodebooks" }
    }

    override fun build(
        targetText: String,
        referenceText: String,
        referenceCodes: Array<IntArray>,
    ): Array<IntArray> {
        val target = cleanText(targetText)
        if (target.isEmpty()) {
            throw IllegalArgumentException("target text must not be empty after cleaning")
        }
        if (referenceCodes.size != numCodebooks) {
            throw IllegalArgumentException(
                "referenceCodes must have $numCodebooks rows, got ${referenceCodes.size}",
            )
        }
        val frames = referenceCodes[0].size
        if (frames == 0) {
            throw IllegalArgumentException("referenceCodes must have at least one frame")
        }
        for (k in 0 until numCodebooks) {
            val row = referenceCodes[k]
            if (row.size != frames) {
                throw IllegalArgumentException(
                    "referenceCodes rows must have equal length $frames, row $k has ${row.size}",
                )
            }
            for (frame in 0 until frames) {
                if (row[frame] < 0) {
                    throw IllegalArgumentException(
                        "referenceCodes must be non-negative, row $k frame $frame is ${row[frame]}",
                    )
                }
            }
        }

        val semanticIds = IntArray(frames)
        for (frame in 0 until frames) {
            val tokenId = referenceCodes[0][frame].toLong() + semanticBeginId.toLong()
            if (tokenId < 0L || tokenId > Int.MAX_VALUE.toLong()) {
                throw IllegalArgumentException(
                    "semantic token id out of Int range for code ${referenceCodes[0][frame]} " +
                        "with semanticBeginId $semanticBeginId",
                )
            }
            semanticIds[frame] = tokenId.toInt()
        }

        val prefix = encodeParts(prefixParts(referenceText))
        val suffix = encodeParts(suffixParts(target))
        val rowSize = prefix.size + frames + suffix.size
        val packed = Array(numCodebooks + 1) { IntArray(rowSize) }

        val textRow = packed[0]
        prefix.copyInto(textRow, 0)
        semanticIds.copyInto(textRow, prefix.size)
        suffix.copyInto(textRow, prefix.size + frames)

        for (k in 1..numCodebooks) {
            referenceCodes[k - 1].copyInto(packed[k], prefix.size)
        }
        return packed
    }

    override fun sharedPrefixLength(referenceText: String, referenceCodes: Array<IntArray>): Int {
        var total = 0
        for (part in prefixParts(referenceText)) {
            total += tokenizer.encode(part).size
        }
        total += referenceCodes[0].size
        total += tokenizer.encode("<|im_end|>\n").size
        total += tokenizer.encode("<|im_start|>user\n").size
        return total
    }

    private fun prefixParts(referenceText: String): List<String> = listOf(
        "<|im_start|>system\n",
        "convert the provided text to speech reference to the following:\n\nText:\n",
        formatReferenceText(referenceText),
        "\n\nSpeech:\n",
    )

    private fun suffixParts(cleanedTarget: String): List<String> = listOf(
        "<|im_end|>\n",
        "<|im_start|>user\n",
        cleanedTarget,
        "<|im_end|>\n",
        "<|im_start|>assistant\n<|voice|>",
    )

    /** 每个 part 独立 encode 再首尾拼接。 */
    private fun encodeParts(parts: List<String>): IntArray {
        val encoded = parts.map { tokenizer.encode(it) }
        var total = 0
        for (part in encoded) total += part.size
        val out = IntArray(total)
        var position = 0
        for (part in encoded) {
            part.copyInto(out, position)
            position += part.size
        }
        return out
    }

    companion object {
        /**
         * 官方的 CJK 范围（用于“两侧都是 CJK 时去掉它们之间的换行空白”）。
         * 按码点判断，覆盖 BMP 与扩展 B 的 U+20000..U+2FA1F。
         */
        private fun isCjk(codePoint: Int): Boolean = when (codePoint) {
            in 0x1100..0x11FF,
            in 0x2E80..0x2FDF,
            in 0x3000..0x303F,
            in 0x3040..0x30FF,
            in 0x3100..0x31FF,
            in 0x3400..0x4DBF,
            in 0x4E00..0x9FFF,
            in 0xA960..0xA97F,
            in 0xAC00..0xD7A3,
            in 0xD7B0..0xD7FF,
            in 0xF900..0xFAFF,
            in 0xFE30..0xFE4F,
            in 0xFF01..0xFF9F,
            in 0x20000..0x2FA1F,
            -> true
            else -> false
        }

        /**
         * 与 Python `str.isspace()` / `re` 的 `\s` 对齐：在 JDK 17 上
         * `Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x85`
         * 恰好是 Python 的 29 个 Unicode 空白码点（含 U+001C..001F、U+0085、U+00A0、
         * U+2007、U+202F，且不含 U+180E、U+200B、U+FEFF）。
         */
        private fun isPythonWhitespace(codePoint: Int): Boolean =
            Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || codePoint == 0x85

        /** 官方 `_LINE_BREAK_RE = [\r\n\v\f\x1c-\x1e\x85\u2028\u2029]`。 */
        private fun isLineBreak(codePoint: Int): Boolean = when (codePoint) {
            0x0D, 0x0A, 0x0B, 0x0C, 0x1C, 0x1D, 0x1E, 0x85, 0x2028, 0x2029 -> true
            else -> false
        }

        /**
         * 对应 Python `unicodedata.category(char).startswith("C")`。
         * Java 的类别：UNASSIGNED(0), CONTROL(15), FORMAT(16), SURROGATE(19), PRIVATE_USE(18)。
         */
        private fun isCategoryC(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
            // Java 17 的 Unicode 表（13.0）比 Python 3.12（15.0）旧：被 Java 视为 UNASSIGNED 的码点里
            // 有 5318 个在 Unicode 15 已分配（L/M/N/P/S 类），Python 不会删它们，这里用实测区间表排除。
            Character.UNASSIGNED.toInt() -> !Audio8PromptEncoderUnicodeData.isPythonAssigned(codePoint)
            Character.CONTROL.toInt(),
            Character.FORMAT.toInt(),
            Character.SURROGATE.toInt(),
            Character.PRIVATE_USE.toInt(),
            -> true
            else -> false
        }

        /**
         * 官方 `<\|speaker:\d+\|>`：Python 的 `\d` 是 Unicode Nd（Unicode 15 共 680 个码点），
         * 而 JDK 17 的 `\d` 只有 650 个，缺 3 个新数字块（各 10 个码点）：
         * U+11F50..U+11F59 KAWI、U+16AC0..U+16AC9 TANGSA、U+1E4F0..U+1E4F9 NAG MUNDARI。
         * 因此不用 `\d`，改为「Java 的 \d 再加上这三段」（增补平面数字用 Java 的码点转义 `\x{…}` 书写）。
         */
        // 不使用 Pattern.UNICODE_CHARACTER_CLASS：Android ICU 正则不支持该标志；\p{Nd} 本身始终是 Unicode 类别。
        private val SPEAKER_RE: Pattern = Pattern.compile(
            "<\\|speaker:(?:[0-9\\p{Nd}\\x{11F50}-\\x{11F59}\\x{16AC0}-\\x{16AC9}\\x{1E4F0}-\\x{1E4F9}])+\\|>",
        )

        /**
         * 对应官方 `clean_text`：
         * 1. 逐码点保留 Python isspace 的字符；其余类别以 C 开头的字符删除；
         * 2. 对每个 `\s+` 段：含换行类且左右紧邻字符都属于 CJK 时删除，否则替换为单个空格；
         * 3. 去掉首尾空白。
         *
         * 按 Unicode 码点（而不是 UTF-16 Char）迭代，避免把 emoji 等增补平面字符的代理项误删。
         */
        @JvmStatic
        fun cleanText(text: String): String {
            // 第一遍：过滤 C 类字符，保留 Python 空白。
            var filtered = IntArray(maxOf(16, text.length))
            var count = 0
            var index = 0
            val length = text.length
            while (index < length) {
                val codePoint = text.codePointAt(index)
                index += Character.charCount(codePoint)
                if (isPythonWhitespace(codePoint) || !isCategoryC(codePoint)) {
                    if (count == filtered.size) filtered = filtered.copyOf(filtered.size * 2)
                    filtered[count++] = codePoint
                }
            }

            // 第二遍：归一化空白。左右邻字符取自删除 C 类之后、归一化之前的序列。
            val out = StringBuilder(count)
            var i = 0
            while (i < count) {
                val codePoint = filtered[i]
                if (!isPythonWhitespace(codePoint)) {
                    out.appendCodePoint(codePoint)
                    i++
                    continue
                }
                var end = i + 1
                var hasLineBreak = isLineBreak(codePoint)
                while (end < count && isPythonWhitespace(filtered[end])) {
                    if (isLineBreak(filtered[end])) hasLineBreak = true
                    end++
                }
                val foldInsideCjk = hasLineBreak && i > 0 && end < count &&
                    isCjk(filtered[i - 1]) && isCjk(filtered[end])
                if (!foldInsideCjk) out.append(' ')
                i = end
            }

            // 第三遍：Python str.strip()。此时残留空白只有 ' '。
            var start = 0
            var stop = out.length
            while (start < stop && out[start] == ' ') start++
            while (stop > start && out[stop - 1] == ' ') stop--
            return out.substring(start, stop)
        }

        /** 对应官方 `format_reference_text`：clean 后缺少 `<|speaker:N|>` 时在最前面补 `<|speaker:0|>`。 */
        @JvmStatic
        fun formatReferenceText(text: String): String {
            val cleaned = cleanText(text)
            return if (SPEAKER_RE.matcher(cleaned).find()) cleaned else "<|speaker:0|>$cleaned"
        }
    }
}
