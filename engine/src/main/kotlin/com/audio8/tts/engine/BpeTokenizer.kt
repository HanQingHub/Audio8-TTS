package com.audio8.tts.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.text.Normalizer
import java.util.regex.Pattern

/**
 * 纯 JVM 的 HuggingFace `tokenizer.json` 字节级 BPE 分词器。
 *
 * 支持 Audio8-TTS 发布的两种词表（0.1B 与 0.6B），行为对应官方
 * `tokenizers.Tokenizer.encode(text, add_special_tokens=False)`：
 *
 * 1. normalizer（0.1B 无，0.6B 为 NFC）作用于完整输入；
 * 2. 先按 added_tokens 做“最左起始位置、同起点最长优先”的原子切分，
 *    special 与普通 added token 都直接产出一个 id，不再经过 BPE；
 * 3. 其余片段依次经过 pre_tokenizer（Punctuation / Split / ByteLevel）；
 * 4. ByteLevel 已经用 GPT-2 的 bytes-to-unicode 映射把每个 UTF-8 字节
 *    变为一个可见字符；对每个片段按 merges 的 rank 做 BPE：
 *    每轮选 rank 最小的相邻 pair（同 rank 取最左），只合并该处，
 *    直到没有可合并的 pair，最后得到的就是词表 id。
 *
 * 加载时把 merges 预编译成 `(leftId, rightId) -> rank` 的表以及
 * `rank -> mergedId`，编码阶段不再做字符串拼接或反复查词表。
 */
class BpeTokenizer private constructor(
    private val normalization: TextNormalization,
    private val preTokenizerOps: List<PreTokenizeOp>,
    private val addedTokens: AddedTokenMatcher,
    private val merges: MergeTable,
) : Audio8Tokenizer {

    override fun encode(text: String): IntArray {
        val normalized = normalization.apply(text)
        if (normalized.isEmpty()) return IntArray(0)
        val sink = IntList(maxOf(16, normalized.length))
        encodeNormalized(normalized, sink)
        return sink.toIntArray()
    }

    private fun encodeNormalized(text: String, sink: IntList) {
        if (addedTokens.isEmpty) {
            encodeGap(text, sink)
            return
        }
        // 与 tokenizers 的 AddedVocabulary 一致：从左到右找最早可匹配的起点，
        // 同一起点取最长的 added token；没有匹配的区间继续走普通预分词。
        var cursor = 0
        var gapStart = 0
        val length = text.length
        while (cursor < length) {
            var node = 0
            var scan = cursor
            var bestId = -1
            var bestEnd = -1
            while (scan < length) {
                val next = addedTokens.transition(node, text[scan]) ?: break
                node = next
                scan++
                val tokenId = addedTokens.tokenIdAt(node)
                if (tokenId >= 0) {
                    bestId = tokenId
                    bestEnd = scan
                }
            }
            if (bestId >= 0) {
                if (gapStart < cursor) encodeGap(text.substring(gapStart, cursor), sink)
                sink.add(bestId)
                cursor = bestEnd
                gapStart = bestEnd
            } else {
                cursor++
            }
        }
        if (gapStart < length) encodeGap(text.substring(gapStart), sink)
    }

    private fun encodeGap(gap: String, sink: IntList) {
        if (gap.isEmpty()) return
        var pieces: List<String> = listOf(gap)
        for (op in preTokenizerOps) {
            pieces = op.apply(pieces)
        }
        for (piece in pieces) {
            if (piece.isNotEmpty()) merges.appendBpe(piece, sink)
        }
    }

    companion object {
        /** GPT-2 `bytes_to_unicode()` 的 byte -> 可见 Unicode 字符表（256 项）。 */
        private val BYTE_TO_UNICODE: CharArray = buildByteToUnicode()

        private fun buildByteToUnicode(): CharArray {
            val table = CharArray(256)
            var extra = 0
            for (byte in 0..255) {
                val direct = byte in 0x21..0x7E || byte in 0xA1..0xAC || byte in 0xAE..0xFF
                table[byte] = if (direct) {
                    byte.toChar()
                } else {
                    (256 + extra).toChar().also { extra++ }
                }
            }
            return table
        }

        private val JSON = Json { ignoreUnknownKeys = true }

        /**
         * 读取 HuggingFace `tokenizer.json`。只解析字节级 BPE 实际需要的字段；
         * 对模型文件里出现、但本实现未覆盖的配置直接报错，避免静默给出不同结果。
         *
         * When [cacheDir] is provided, the compiled tables (merge ranks, merged ids, added-token trie
         * and byte symbol ids) are persisted in a compact binary cache keyed by the tokenizer file's
         * size+mtime, so later cold starts skip JSON parsing and merge-table compilation.
         */
        @JvmStatic
        fun fromFile(path: Path, cacheDir: Path? = null): BpeTokenizer {
            val cacheFile: Path? = cacheDir?.let { dir ->
                try {
                    val sig = "${Files.size(path)}:${Files.getLastModifiedTime(path).toMillis()}:1"
                    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(sig.toByteArray(Charsets.UTF_8))
                    val tag = digest.take(6).joinToString("") { "%02x".format(it) }
                    dir.resolve("tokenizer.$tag.bin")
                } catch (_: Exception) { null }
            }
            if (cacheFile != null && Files.isRegularFile(cacheFile)) {
                try {
                    return loadCompiled(cacheFile)
                } catch (_: Exception) {
                    runCatching { Files.deleteIfExists(cacheFile) }
                }
            }
            // Android API 26..33 do not expose java.nio.file.Files.readString; read the bytes directly.
            val jsonText = String(Files.readAllBytes(path), Charsets.UTF_8)
            val dto = JSON.decodeFromString<TokenizerFileDto>(jsonText)
            val model = dto.model
            require(model.type == "BPE") { "Unsupported model type: ${model.type}" }
            require(model.unkToken == null) { "unk_token is not supported by this byte-level model" }
            require(model.dropout == null) { "BPE dropout is not supported" }
            require(model.byteFallback == false) { "byte_fallback is not supported" }
            require(!model.fuseUnk && !model.ignoreMerges) { "fuse_unk / ignore_merges are not supported" }
            require(model.continuingSubwordPrefix.isNullOrEmpty()) { "continuing_subword_prefix is not supported" }
            require(model.endOfWordSuffix.isNullOrEmpty()) { "end_of_word_suffix is not supported" }

            val normalization = parseNormalizer(dto.normalizer)
            val preTokenizer = dto.preTokenizer
                ?: throw IllegalArgumentException("tokenizer.json has no pre_tokenizer")
            val ops = ArrayList<PreTokenizeOp>()
            parsePreTokenizer(preTokenizer, ops)

            val vocab = model.vocab
            val added = AddedTokenMatcher(vocabSize = vocab.size)
            val addedPairs = ArrayList<Pair<String, Int>>(dto.addedTokens.size)
            for (token in dto.addedTokens) {
                require(token.content.isNotEmpty()) { "Added token content must not be empty" }
                require(!token.singleWord && !token.lstrip && !token.rstrip) {
                    "single_word / lstrip / rstrip added tokens are not supported: ${token.content}"
                }
                require(!token.normalized) {
                    "Normalized added tokens are not supported: ${token.content}"
                }
                require(token.id >= 0) { "Negative added token id for ${token.content}" }
                added.insert(token.content, token.id)
                addedPairs.add(token.content to token.id)
            }

            val rankCount = model.merges.size
            val rankByPair = HashMap<Long, Int>(capacityFor(rankCount))
            val mergedIdByRank = IntArray(rankCount)
            for (rank in 0 until rankCount) {
                val pair = model.merges[rank]
                require(pair.size == 2) { "Invalid merge entry at rank $rank: $pair" }
                val first = pair[0]
                val second = pair[1]
                val leftId = vocab[first]
                    ?: throw IllegalArgumentException("Merge operand '$first' at rank $rank is not in vocab")
                val rightId = vocab[second]
                    ?: throw IllegalArgumentException("Merge operand '$second' at rank $rank is not in vocab")
                val mergedToken = first + second
                val mergedId = vocab[mergedToken]
                    ?: throw IllegalArgumentException("Merged token '$mergedToken' at rank $rank is not in vocab")
                val key = pairKey(leftId, rightId)
                if (!rankByPair.containsKey(key)) {
                    // 重复 pair 只有最早的 rank 生效（两个官方模型均无重复，这里做防御）。
                    rankByPair[key] = rank
                }
                mergedIdByRank[rank] = mergedId
            }

            // 字节映射字符（均为 BMP 单字符）-> 初始符号的词表 id。
            val symbolIdByChar = IntArray(MAPPED_CHAR_LIMIT) { -1 }
            for (byte in 0..255) {
                val ch = BYTE_TO_UNICODE[byte]
                symbolIdByChar[ch.code] = vocab[ch.toString()] ?: -1
            }
            val mergeTable = MergeTable(rankByPair, mergedIdByRank, symbolIdByChar)
            val tokenizer = BpeTokenizer(normalization, ops, added, mergeTable)
            if (cacheFile != null) {
                try {
                    saveCompiled(cacheFile, normalization, preTokenizer.toString(), addedPairs, mergeTable)
                } catch (_: Exception) {
                    // Cache persistence is best-effort; the parsed tokenizer is already valid.
                }
            }
            return tokenizer
        }

        private const val CACHE_MAGIC = 0x41385431 // 'A8T1'
        private const val CACHE_VERSION = 1

        private fun saveCompiled(
            file: Path,
            normalization: TextNormalization,
            preTokenizerJson: String,
            addedPairs: List<Pair<String, Int>>,
            mergeTable: MergeTable,
        ) {
            Files.createDirectories(file.parent)
            val tmp = Files.createTempFile(file.parent, ".tokenizer-", ".tmp")
            try {
                java.io.DataOutputStream(java.io.BufferedOutputStream(Files.newOutputStream(tmp), 1 shl 16)).use { out ->
                    out.writeInt(CACHE_MAGIC)
                    out.writeInt(CACHE_VERSION)
                    out.writeUTF(normalization.name)
                    out.writeUTF(preTokenizerJson)
                    out.writeInt(addedPairs.size)
                    for ((content, id) in addedPairs) {
                        out.writeUTF(content)
                        out.writeInt(id)
                    }
                    mergeTable.writeTo(out)
                }
                try {
                    Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                runCatching { Files.deleteIfExists(tmp) }
            }
        }

        private fun loadCompiled(file: Path): BpeTokenizer {
            java.io.DataInputStream(java.io.BufferedInputStream(Files.newInputStream(file), 1 shl 16)).use { input ->
                if (input.readInt() != CACHE_MAGIC) throw IllegalArgumentException("bad tokenizer cache magic")
                if (input.readInt() != CACHE_VERSION) throw IllegalArgumentException("bad tokenizer cache version")
                val normalization = TextNormalization.valueOf(input.readUTF())
                val preTokenizerElement = Json.parseToJsonElement(input.readUTF())
                val ops = ArrayList<PreTokenizeOp>()
                parsePreTokenizer(preTokenizerElement, ops)
                val addedCount = input.readInt()
                if (addedCount < 0 || addedCount > 100_000) throw IllegalArgumentException("bad added token count")
                val added = AddedTokenMatcher(0)
                repeat(addedCount) {
                    val content = input.readUTF()
                    val id = input.readInt()
                    added.insert(content, id)
                }
                val mergeTable = MergeTable.readFrom(input)
                return BpeTokenizer(normalization, ops, added, mergeTable)
            }
        }

        private fun capacityFor(size: Int): Int {
            if (size <= 0) return 1
            return minOf(Int.MAX_VALUE - 8, maxOf(16, (size.toLong() * 4L / 3L + 1L).toInt()))
        }

        private fun pairKey(leftId: Int, rightId: Int): Long =
            (leftId.toLong() shl 32) or (rightId.toLong() and 0xFFFFFFFFL)

        /** bytes_to_unicode 的结果最大到 U+0143（323），数组多留一点余量。 */
        private const val MAPPED_CHAR_LIMIT = 0x150

        private fun parseNormalizer(element: JsonElement?): TextNormalization {
            if (element == null || element is JsonNull) return TextNormalization.NONE
            val type = (element as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull
                ?: throw IllegalArgumentException("Unsupported normalizer: $element")
            return when (type) {
                "NFC" -> TextNormalization.NFC
                "NFD" -> TextNormalization.NFD
                "NFKC" -> TextNormalization.NFKC
                "NFKD" -> TextNormalization.NFKD
                else -> throw IllegalArgumentException("Unsupported normalizer: $type")
            }
        }

        private fun compileRegex(expression: String): Pattern =
            // 与 tokenizers 使用的 Rust regex 对齐：\s 为 Unicode White_Space，
            // \p{L}/\p{N}/\p{M}/... 为 Unicode General_Category；(?i) 做 Unicode 大小写折叠。
            // 注意：Android 的 ICU 正则不支持 Pattern.UNICODE_CHARACTER_CLASS（会抛
            // "UNICODE_CHARACTER_CLASS flag not supported"），因此不依赖该标志：
            // \p{...} 在 JVM 与 Android 上都始终按 Unicode 类别解释，而 \s/\S/\d 在
            // expandUnicodeRegex 中被改写为显式的 Unicode 类，两种平台语义一致。
            Pattern.compile(
                expandUnicodeRegex(expression),
                Pattern.UNICODE_CASE,
            )

        /** 不在 BpeTokenizerUnicodeData 中的属性返回 null；已知补充项返回字符类内部片段（可为空串）。 */
        private fun supplementBody(name: String): String? = BpeTokenizerUnicodeData.supplementClassBody(name)

        /**
         * 与 Rust regex 的 `\d` 等价的「字符类内部」片段：Unicode 类别 Nd（JDK 17 的 650 个码点）
         * 加上 tokenizers 内置更新 Unicode 版本里新增的 Nd 码点。不依赖 UNICODE_CHARACTER_CLASS。
         */
        private fun unicodeDigitBody(): String {
            val extra = supplementBody("d")
            require(extra != null) { "Missing digit supplement table" }
            return "\\p{Nd}" + extra
        }

        /**
         * 把 Rust regex（tokenizers 内置版本）语义的 `\p{X}` / `\d` 翻译成 JDK 17 可执行、
         * 且与 Rust 结果逐码点一致的形式：Java 已有集合是 Rust 集合的子集，
         * 所以「正类」就是 Java 原集合并入补充区间；`\` 在字符类内同样成立。
         *
         * 对取反字符类 `[^...]`：Rust 的 `[^A]`（A = Java集合 ∪ 补充集合）等于
         * Java 的 `[^Java集合] ∩ [^补充集合]`，用 Java 的字符类交集 `[[^...]&&[^...]]` 表达。
         * 两个官方模型的 pattern 只包含这类简单字符类，遇到不支持的写法直接报错而不是静默算错。
         */
        internal fun expandUnicodeRegex(expression: String): String {
            val out = StringBuilder(expression.length + 8192)
            val n = expression.length
            var i = 0
            while (i < n) {
                val c = expression[i]
                if (c == '\\' && i + 1 < n) {
                    val next = expression[i + 1]
                    if (next == 'p' && i + 2 < n && expression[i + 2] == '{') {
                        val close = expression.indexOf('}', i + 3)
                        require(close > 0) { "Unterminated Unicode property in regex: $expression" }
                        val name = expression.substring(i + 3, close)
                        val extra = supplementBody(name)
                        val literal = expression.substring(i, close + 1)
                        if (extra == null) {
                            out.append(literal)
                        } else {
                            out.append("(?:").append(literal)
                            if (extra.isNotEmpty()) out.append("|[").append(extra).append(']')
                            out.append(')')
                        }
                        i = close + 1
                        continue
                    }
                    if (next == 'd') {
                        // 不用 \d：没有 UNICODE_CHARACTER_CLASS 时 JDK/Android 的 \d 只有 ASCII。
                        out.append('[').append(unicodeDigitBody()).append(']')
                        i += 2
                        continue
                    }
                    if (next == 's') {
                        out.append("\\p{IsWhite_Space}")
                        i += 2
                        continue
                    }
                    if (next == 'S') {
                        out.append("\\P{IsWhite_Space}")
                        i += 2
                        continue
                    }
                    require(next != 'P' && next != 'D') {
                        "Negated Unicode property \\$next is not supported by regex expansion: $expression"
                    }
                    out.append(c).append(next)
                    i += 2
                    continue
                }
                if (c == '[') {
                    // 扫描一个字符类到配对的 ']'（支持起始字面量 ']' 与反斜杠转义，不支持嵌套 '['）。
                    var j = i + 1
                    var negated = false
                    if (j < n && expression[j] == '^') {
                        negated = true
                        j++
                    }
                    val contentStart = j
                    if (j < n && expression[j] == ']') j++
                    var raw = StringBuilder()
                    val extraBody = StringBuilder()
                    var closed = false
                    while (j < n) {
                        val ch = expression[j]
                        if (ch == '\\' && j + 1 < n) {
                            val nxt = expression[j + 1]
                            if (nxt == 'p' && j + 2 < n && expression[j + 2] == '{') {
                                val close = expression.indexOf('}', j + 3)
                                require(close > 0) { "Unterminated Unicode property in regex: $expression" }
                                val name = expression.substring(j + 3, close)
                                val extra = supplementBody(name)
                                require(extra != null) { "Unsupported property \\p{$name} inside character class" }
                                raw.append(expression, j, close + 1)
                                extraBody.append(extra)
                                j = close + 1
                                continue
                            }
                            if (nxt == 'd') {
                                val extra = supplementBody("d")
                                require(extra != null) { "Missing digit supplement table" }
                                raw.append("\\d")
                                extraBody.append(extra)
                                j += 2
                                continue
                            }
                            if (nxt == 's') {
                                raw.append("\\p{IsWhite_Space}")
                                j += 2
                                continue
                            }
                            require(nxt != 'P' && nxt != 'D') {
                                "Negated Unicode property \\$nxt is not supported: $expression"
                            }
                            raw.append(expression, j, j + 2)
                            j += 2
                            continue
                        }
                        if (ch == ']') {
                            closed = true
                            break
                        }
                        require(ch != '[') { "Nested character class is not supported: $expression" }
                        raw.append(ch)
                        j++
                    }
                    require(closed) { "Unterminated character class in regex: $expression" }
                    val rawText = expression.substring(contentStart, j)
                    if (extraBody.isEmpty()) {
                        out.append(expression, i, j + 1)
                    } else if (!negated) {
                        out.append('[').append(rawText).append(extraBody).append(']')
                    } else {
                        out.append("[[^").append(rawText).append("]&&[^").append(extraBody).append("]]")
                    }
                    i = j + 1
                    continue
                }
                out.append(c)
                i++
            }
            return out.toString()
        }

        private fun parsePreTokenizer(element: JsonElement, out: MutableList<PreTokenizeOp>) {
            val obj = element as? JsonObject
                ?: throw IllegalArgumentException("Unsupported pre_tokenizer: $element")
            when (val type = obj.getValue("type").jsonPrimitive.content) {
                "Sequence" -> {
                    for (child in obj.getValue("pretokenizers").jsonArray) {
                        parsePreTokenizer(child, out)
                    }
                }
                "Punctuation" -> {
                    val behavior = obj["behavior"]?.jsonPrimitive?.contentOrNull ?: "Isolated"
                    require(behavior == "Contiguous" || behavior == "Isolated") {
                        "Unsupported Punctuation behavior: $behavior"
                    }
                    out.add(PunctuationOp(contiguous = behavior == "Contiguous"))
                }
                "Split" -> {
                    val pattern = obj.getValue("pattern")
                    val regex = when (pattern) {
                        is JsonPrimitive -> pattern.content
                        is JsonObject -> {
                            val value = pattern["Regex"] ?: pattern["String"]
                                ?: throw IllegalArgumentException("Unsupported Split pattern: $pattern")
                            value.jsonPrimitive.content
                        }
                        else -> throw IllegalArgumentException("Unsupported Split pattern: $pattern")
                    }
                    val behavior = obj["behavior"]?.jsonPrimitive?.contentOrNull ?: "Isolated"
                    require(behavior == "Isolated") { "Unsupported Split behavior: $behavior" }
                    val invert = obj["invert"]?.jsonPrimitive?.booleanOrNull ?: false
                    require(!invert) { "Inverted Split is not supported" }
                    out.add(SplitOp(compileRegex(regex)))
                }
                "ByteLevel" -> {
                    val addPrefixSpace = obj["add_prefix_space"]?.jsonPrimitive?.booleanOrNull ?: true
                    val useRegex = obj["use_regex"]?.jsonPrimitive?.booleanOrNull ?: true
                    require(!addPrefixSpace) { "ByteLevel(add_prefix_space=true) is not supported" }
                    require(!useRegex) { "ByteLevel(use_regex=true) is not supported" }
                    out.add(ByteLevelOp)
                }
                else -> throw IllegalArgumentException("Unsupported pre_tokenizer: $type")
            }
        }
    }
}

/** 加载阶段确定的规范化方式，避免每次 encode 再解析配置。 */
private enum class TextNormalization {
    NONE, NFC, NFD, NFKC, NFKD;

    fun apply(text: String): String = when (this) {
        NONE -> text
        NFC -> normalizeNfc(text)
        NFD -> Normalizer.normalize(text, Normalizer.Form.NFD)
        NFKC -> Normalizer.normalize(text, Normalizer.Form.NFKC)
        NFKD -> Normalizer.normalize(text, Normalizer.Form.NFKD)
    }

    /**
     * tokenizers 的 NFC 使用 Rust unicode-normalization，它与 JDK/Python 有一处可观测差异：
     * U+11935 + U+11930 在 Rust 中不组合成 U+11938（直接写 U+11938 仍保持原样）。
     * 逐码点实测（含补充平面与 U+1E08F 等新字符）显示 Java 17 的 NFC 与 Rust 仅差这一对，
     * 因此先做标准 NFC，再把相邻的 U+11935 U+11930 拆回——这恰好等于 Rust 的输出。
     * NFC/NFKC 是幂等等价的单次规范化，其他组合都不会产生该序列。
     */
    private fun normalizeNfc(text: String): String {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        // U+11935 的 UTF-16 编码为 D807 DD35；U+11938 为 D807 DD38；U+11930 为 D807 DD30。
        if (normalized.indexOf("\uD807\uDD35") < 0) return normalized
        val out = StringBuilder(normalized.length + 1)
        var i = 0
        val n = normalized.length
        while (i < n) {
            val c = normalized[i]
            if (c == '\uD807' && i + 1 < n && normalized[i + 1] == '\uDD38') {
                out.append("\uD807\uDD35\uD807\uDD30")
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}

/** tokenizers 的 pre_tokenizer 步骤；输入/输出都是原始（尚未字节映射）的字符串片段。 */
private sealed class PreTokenizeOp {
    abstract fun apply(pieces: List<String>): List<String>
}

/**
 * `Punctuation`：ASCII 标点符号（is_ascii_punctuation，含 + = < > $ 等）
 * 与 Unicode General_Category P* 视为标点。Contiguous 把连续标点合成一段；
 * Isolated 则每个标点单独一段。其余字符各自连续成段。
 */
private class PunctuationOp(private val contiguous: Boolean) : PreTokenizeOp() {
    override fun apply(pieces: List<String>): List<String> {
        val out = ArrayList<String>(pieces.size + 8)
        for (piece in pieces) {
            val length = piece.length
            if (length == 0) continue
            var start = 0
            while (start < length) {
                val cp = piece.codePointAt(start)
                val punct = isPunctuation(cp)
                if (!contiguous && punct) {
                    val next = start + Character.charCount(cp)
                    out.add(piece.substring(start, next))
                    start = next
                    continue
                }
                var end = start + Character.charCount(cp)
                while (end < length) {
                    val next = piece.codePointAt(end)
                    if (isPunctuation(next) != punct) break
                    end += Character.charCount(next)
                }
                out.add(piece.substring(start, end))
                start = end
            }
        }
        return out
    }

    private fun isPunctuation(cp: Int): Boolean {
        // 与 tokenizers 0.22.2 的 `pre_tokenizers.Punctuation` 逐码点对照生成的区间表
        // （Unicode 类别 P*，外加 ASCII 中非字母数字的 $ + < = > ^ ` | ~ 等）。
        // 不直接用 Character.getType，是因为 JDK 17 的 Unicode 数据版本比 tokenizers 旧，
        // 约 130 个较新的标点码点会被误判（例如 U+2E45、U+61D）。
        return containsCodePoint(PUNCTUATION_RANGES, cp)
    }

    private companion object {
        /** 见 [PunctuationOp.isPunctuation]。 */
        val PUNCTUATION_RANGES = intArrayOf(
        0x21, 0x2F, 0x3A, 0x40, 0x5B, 0x60, 0x7B, 0x7E, 0xA1, 0xA1, 0xA7, 0xA7, 0xAB, 0xAB, 0xB6, 0xB7,
        0xBB, 0xBB, 0xBF, 0xBF, 0x37E, 0x37E, 0x387, 0x387, 0x55A, 0x55F, 0x589, 0x58A, 0x5BE, 0x5BE,
        0x5C0, 0x5C0, 0x5C3, 0x5C3, 0x5C6, 0x5C6, 0x5F3, 0x5F4, 0x609, 0x60A, 0x60C, 0x60D, 0x61B, 0x61B,
        0x61E, 0x61F, 0x66A, 0x66D, 0x6D4, 0x6D4, 0x700, 0x70D, 0x7F7, 0x7F9, 0x830, 0x83E, 0x85E, 0x85E,
        0x964, 0x965, 0x970, 0x970, 0xAF0, 0xAF0, 0xDF4, 0xDF4, 0xE4F, 0xE4F, 0xE5A, 0xE5B, 0xF04, 0xF12,
        0xF14, 0xF14, 0xF3A, 0xF3D, 0xF85, 0xF85, 0xFD0, 0xFD4, 0xFD9, 0xFDA, 0x104A, 0x104F,
        0x10FB, 0x10FB, 0x1360, 0x1368, 0x1400, 0x1400, 0x166D, 0x166E, 0x169B, 0x169C, 0x16EB, 0x16ED,
        0x1735, 0x1736, 0x17D4, 0x17D6, 0x17D8, 0x17DA, 0x1800, 0x180A, 0x1944, 0x1945, 0x1A1E, 0x1A1F,
        0x1AA0, 0x1AA6, 0x1AA8, 0x1AAD, 0x1B5A, 0x1B60, 0x1BFC, 0x1BFF, 0x1C3B, 0x1C3F, 0x1C7E, 0x1C7F,
        0x1CC0, 0x1CC7, 0x1CD3, 0x1CD3, 0x2010, 0x2027, 0x2030, 0x2043, 0x2045, 0x2051, 0x2053, 0x205E,
        0x207D, 0x207E, 0x208D, 0x208E, 0x2308, 0x230B, 0x2329, 0x232A, 0x2768, 0x2775, 0x27C5, 0x27C6,
        0x27E6, 0x27EF, 0x2983, 0x2998, 0x29D8, 0x29DB, 0x29FC, 0x29FD, 0x2CF9, 0x2CFC, 0x2CFE, 0x2CFF,
        0x2D70, 0x2D70, 0x2E00, 0x2E2E, 0x2E30, 0x2E42, 0x3001, 0x3003, 0x3008, 0x3011, 0x3014, 0x301F,
        0x3030, 0x3030, 0x303D, 0x303D, 0x30A0, 0x30A0, 0x30FB, 0x30FB, 0xA4FE, 0xA4FF, 0xA60D, 0xA60F,
        0xA673, 0xA673, 0xA67E, 0xA67E, 0xA6F2, 0xA6F7, 0xA874, 0xA877, 0xA8CE, 0xA8CF, 0xA8F8, 0xA8FA,
        0xA8FC, 0xA8FC, 0xA92E, 0xA92F, 0xA95F, 0xA95F, 0xA9C1, 0xA9CD, 0xA9DE, 0xA9DF, 0xAA5C, 0xAA5F,
        0xAADE, 0xAADF, 0xAAF0, 0xAAF1, 0xABEB, 0xABEB, 0xFD3E, 0xFD3F, 0xFE10, 0xFE19, 0xFE30, 0xFE52,
        0xFE54, 0xFE61, 0xFE63, 0xFE63, 0xFE68, 0xFE68, 0xFE6A, 0xFE6B, 0xFF01, 0xFF03, 0xFF05, 0xFF0A,
        0xFF0C, 0xFF0F, 0xFF1A, 0xFF1B, 0xFF1F, 0xFF20, 0xFF3B, 0xFF3D, 0xFF3F, 0xFF3F, 0xFF5B, 0xFF5B,
        0xFF5D, 0xFF5D, 0xFF5F, 0xFF65, 0x10100, 0x10102, 0x1039F, 0x1039F, 0x103D0, 0x103D0,
        0x1056F, 0x1056F, 0x10857, 0x10857, 0x1091F, 0x1091F, 0x1093F, 0x1093F, 0x10A50, 0x10A58,
        0x10A7F, 0x10A7F, 0x10AF0, 0x10AF6, 0x10B39, 0x10B3F, 0x10B99, 0x10B9C, 0x11047, 0x1104D,
        0x110BB, 0x110BC, 0x110BE, 0x110C1, 0x11140, 0x11143, 0x11174, 0x11175, 0x111C5, 0x111C9,
        0x111CD, 0x111CD, 0x111DB, 0x111DB, 0x111DD, 0x111DF, 0x11238, 0x1123D, 0x112A9, 0x112A9,
        0x114C6, 0x114C6, 0x115C1, 0x115D7, 0x11641, 0x11643, 0x1173C, 0x1173E, 0x12470, 0x12474,
        0x16A6E, 0x16A6F, 0x16AF5, 0x16AF5, 0x16B37, 0x16B3B, 0x16B44, 0x16B44, 0x1BC9F, 0x1BC9F,
        0x1DA87, 0x1DA8B
        )

        /** [ranges] 为成对的闭区间 `[lo0, hi0, lo1, hi1, ...]`，按 lo 升序且互不重叠。 */
        fun containsCodePoint(ranges: IntArray, cp: Int): Boolean {
            var lo = 0
            var hi = ranges.size / 2 - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (cp < ranges[mid * 2]) hi = mid - 1
                else if (cp > ranges[mid * 2 + 1]) lo = mid + 1
                else return true
            }
            return false
        }
    }
}

/**
 * `Split(Regex, Isolated)`：Java Pattern.find 从左到右找匹配；
 * 每个匹配段和它前面的非空未匹配段都作为独立片段。
 */
private class SplitOp(private val pattern: Pattern) : PreTokenizeOp() {
    override fun apply(pieces: List<String>): List<String> {
        val out = ArrayList<String>(pieces.size + 8)
        for (piece in pieces) {
            if (piece.isEmpty()) continue
            val matcher = pattern.matcher(piece)
            var previous = 0
            while (matcher.find()) {
                val start = matcher.start()
                val end = matcher.end()
                if (end == start) continue
                if (start > previous) out.add(piece.substring(previous, start))
                out.add(piece.substring(start, end))
                previous = end
            }
            if (previous < piece.length) out.add(piece.substring(previous))
        }
        return out
    }
}

/**
 * `ByteLevel(add_prefix_space=false, use_regex=false)`：不做二次切分，
 * 只把一个片段的 UTF-8 字节逐个经 GPT-2 byte->unicode 映射成可见字符。
 * 只有 243 个可能出现在合法 UTF-8 中的字节，全部在两个模型的词表内。
 */
private object ByteLevelOp : PreTokenizeOp() {
    override fun apply(pieces: List<String>): List<String> {
        val out = ArrayList<String>(pieces.size)
        for (piece in pieces) {
            if (piece.isEmpty()) continue
            val bytes = piece.toByteArray(Charsets.UTF_8)
            val mapped = StringBuilder(bytes.size)
            for (byte in bytes) {
                mapped.append(BYTE_TO_UNICODE_FOR_OPS[byte.toInt() and 0xFF])
            }
            out.add(mapped.toString())
        }
        return out
    }
}

/** ByteLevelOp 与 BpeTokenizer 共用同一张标准 GPT-2 映射表。 */
private val BYTE_TO_UNICODE_FOR_OPS: CharArray = CharArray(256).also { table ->
    var extra = 0
    for (byte in 0..255) {
        val direct = byte in 0x21..0x7E || byte in 0xA1..0xAC || byte in 0xAE..0xFF
        table[byte] = if (direct) byte.toChar() else (256 + extra).toChar().also { extra++ }
    }
}

/**
 * added_tokens 的前缀树。tokenizers 用 Aho-Corasick 的 LeftmostLongest：
 * 最早能匹配的起点优先；同一起点取最长的 content。
 */
private class AddedTokenMatcher(vocabSize: Int) {
    private val children = ArrayList<HashMap<Char, Int>>(initialCapacity).also { it.add(HashMap()) }
    private var tokenIds = IntArray(64) { -1 }
    val isEmpty: Boolean get() = tokenIds[0] == -1 && children.size == 1

    private companion object {
        const val initialCapacity = 1024
    }

    fun insert(content: String, tokenId: Int) {
        var node = 0
        for (ch in content) {
            val map = children[node]
            val existing = map[ch]
            if (existing != null) {
                node = existing
            } else {
                val created = children.size
                children.add(HashMap(2))
                map[ch] = created
                node = created
                if (node >= tokenIds.size) {
                    // 注意：新位置必须填 -1；IntArray.copyOf 扩出来的 0 会被误当成 token id 0。
                    val old = tokenIds
                    tokenIds = IntArray(maxOf(old.size * 2, node + 1)) { -1 }
                    old.copyInto(tokenIds)
                }
            }
        }
        tokenIds[node] = tokenId
    }

    fun transition(node: Int, ch: Char): Int? = children[node][ch]

    fun tokenIdAt(node: Int): Int = tokenIds[node]
}

/** 预编译的 BPE 合并表；初始符号直接是词表 id。 */
private class MergeTable(
    private val rankByPair: HashMap<Long, Int>,
    private val mergedIdByRank: IntArray,
    private val symbolIdByChar: IntArray,
) {
    fun writeTo(out: java.io.DataOutputStream) {
        out.writeInt(mergedIdByRank.size)
        for (v in mergedIdByRank) out.writeInt(v)
        out.writeInt(symbolIdByChar.size)
        for (v in symbolIdByChar) out.writeInt(v)
        out.writeInt(rankByPair.size)
        for ((key, value) in rankByPair) {
            out.writeLong(key)
            out.writeInt(value)
        }
    }

    companion object {
        fun readFrom(input: java.io.DataInputStream): MergeTable {
            val rankCount = input.readInt()
            if (rankCount < 0 || rankCount > 2_000_000) throw IllegalArgumentException("bad merge count")
            val merged = IntArray(rankCount) { input.readInt() }
            val symbolLen = input.readInt()
            if (symbolLen < 0 || symbolLen > 4096) throw IllegalArgumentException("bad symbol table size")
            val symbol = IntArray(symbolLen) { input.readInt() }
            val mapSize = input.readInt()
            if (mapSize < 0 || mapSize > 2_000_000) throw IllegalArgumentException("bad pair table size")
            val map = HashMap<Long, Int>(maxOf(16, mapSize * 4 / 3 + 1))
            repeat(mapSize) {
                val key = input.readLong()
                val value = input.readInt()
                map[key] = value
            }
            return MergeTable(map, merged, symbol)
        }
    }

    /**
     * 对 ByteLevel 映射后的单个片段做 BPE。片段每个 Char 是一个字节的映射字符；
     * 每轮选 rank 最小的相邻 pair（同 rank 取最左），只合并这一处。
     */
    fun appendBpe(piece: String, sink: IntList) {
        val originalLength = piece.length
        if (originalLength == 0) return
        val symbols = IntArray(originalLength)
        for (i in 0 until originalLength) {
            val ch = piece[i]
            val code = ch.code
            val id = if (code < symbolIdByChar.size) symbolIdByChar[code] else -1
            if (id < 0) {
                throw IllegalArgumentException("Character U+${code.toString(16)} is not representable by this tokenizer's byte-level vocabulary")
            }
            symbols[i] = id
        }
        var length = originalLength
        while (length > 1) {
            var bestRank = Int.MAX_VALUE
            var bestPos = -1
            var i = 0
            while (i < length - 1) {
                val key = (symbols[i].toLong() shl 32) or (symbols[i + 1].toLong() and 0xFFFFFFFFL)
                val rank = rankByPair[key]
                if (rank != null && rank < bestRank) {
                    bestRank = rank
                    bestPos = i
                }
                i++
            }
            if (bestPos < 0) break
            symbols[bestPos] = mergedIdByRank[bestRank]
            var shift = bestPos + 1
            while (shift < length - 1) {
                symbols[shift] = symbols[shift + 1]
                shift++
            }
            length--
        }
        for (i in 0 until length) sink.add(symbols[i])
    }
}

/** 简易可增长 IntArray，避免编码过程中装箱。 */
private class IntList(initialCapacity: Int) {
    private var data = IntArray(maxOf(4, initialCapacity))
    private var size = 0

    fun add(value: Int) {
        if (size == data.size) {
            data = data.copyOf(maxOf(data.size * 2, size + 1))
        }
        data[size++] = value
    }

    fun toIntArray(): IntArray = data.copyOf(size)
}

// ---- tokenizer.json 的反序列化结构（只声明用到的字段，其余忽略） ----

@Serializable
private data class TokenizerFileDto(
    val normalizer: JsonElement? = null,
    @SerialName("pre_tokenizer") val preTokenizer: JsonElement? = null,
    @SerialName("added_tokens") val addedTokens: List<AddedTokenDto> = emptyList(),
    val model: BpeModelDto,
)

@Serializable
private data class BpeModelDto(
    val type: String = "BPE",
    val vocab: Map<String, Int>,
    val merges: List<List<String>>,
    val dropout: Double? = null,
    @SerialName("unk_token") val unkToken: String? = null,
    @SerialName("continuing_subword_prefix") val continuingSubwordPrefix: String? = null,
    @SerialName("end_of_word_suffix") val endOfWordSuffix: String? = null,
    @SerialName("fuse_unk") val fuseUnk: Boolean = false,
    @SerialName("byte_fallback") val byteFallback: Boolean = false,
    @SerialName("ignore_merges") val ignoreMerges: Boolean = false,
)

@Serializable
private data class AddedTokenDto(
    val id: Int,
    val content: String,
    @SerialName("single_word") val singleWord: Boolean = false,
    val lstrip: Boolean = false,
    val rstrip: Boolean = false,
    val normalized: Boolean = false,
    val special: Boolean = false,
)
