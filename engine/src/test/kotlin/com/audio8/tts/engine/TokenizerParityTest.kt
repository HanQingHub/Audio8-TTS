package com.audio8.tts.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * 分词器与 PromptBuilder 的官方对照测试（纯 JVM，不需要 Python / 模型权重）。
 *
 * 对照数据由官方 Python `tokenizers 0.22.2` 与 `.research` 里的官方 `prompt.py` 生成，
 * 存放在 `engine/src/test/resources/`：
 * - `tokenizer_golden_0.1B.txt` / `tokenizer_golden_0.6B.txt`：每行 `JSON 字符串<TAB>ids`；
 * - `prompt_golden_0.1B.json` / `prompt_golden_0.6B.json`：官方 PromptBuilder.build /
 *   shared_prefix_length / clean_text / format_reference_text 的完整输出。
 *
 * 测试运行时只需要两个 tokenizer.json（位于 `.research/models/<model>/tokenizer/`，
 * 或由系统属性 `audio8.models.dir` / 环境变量 `AUDIO8_MODELS_DIR` 指定的 models 目录）。
 * 若机器上没有这些词表文件，相关用例会以 JUnit assumption 跳过并打印原因。
 */
class TokenizerParityTest {

    private val json = Json { ignoreUnknownKeys = true }

    // ---------------------------------------------------------------- 定位工具

    /** 从当前工作目录（Gradle 下是 engine/）开始向上找 `.research/models`。 */
    private fun modelsDir(): Path? {
        System.getProperty("audio8.models.dir")?.let { explicit ->
            val p = Paths.get(explicit).toAbsolutePath().normalize()
            if (Files.isRegularFile(p.resolve("0.1B/tokenizer/tokenizer.json"))) return p
            if (Files.isRegularFile(p.resolve("models/0.1B/tokenizer/tokenizer.json"))) return p.resolve("models")
        }
        System.getenv("AUDIO8_MODELS_DIR")?.let { explicit ->
            val p = Paths.get(explicit).toAbsolutePath().normalize()
            if (Files.isRegularFile(p.resolve("0.1B/tokenizer/tokenizer.json"))) return p
        }
        val starts = listOfNotNull(
            System.getProperty("user.dir")?.let { Paths.get(it).toAbsolutePath().normalize() },
            Paths.get("").toAbsolutePath().normalize(),
        ).distinct()
        for (start in starts) {
            var dir: Path? = start
            while (dir != null) {
                val candidate = dir.resolve(".research").resolve("models")
                if (Files.isRegularFile(candidate.resolve("0.1B/tokenizer/tokenizer.json"))) return candidate
                dir = dir.parent
            }
        }
        return null
    }

    private fun tokenizerJson(model: String): Path {
        val dir = modelsDir()
        assumeTrue(
            "找不到 .research/models/$model/tokenizer/tokenizer.json；可用 -Daudio8.models.dir=<models 目录> 指定",
            dir != null,
        )
        val path = dir!!.resolve(model).resolve("tokenizer").resolve("tokenizer.json")
        assumeTrue("词表文件不存在：$path", Files.isRegularFile(path))
        return path
    }

    private fun resource(name: String): String {
        val stream = javaClass.getResourceAsStream("/$name")
            ?: error("测试资源缺失：$name")
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun parseIds(field: String): IntArray =
        if (field.isBlank()) IntArray(0) else field.trim().split(' ').map { it.toInt() }.toIntArray()

    /** 读取 `tokenizer_golden_*.txt`：JSON 文本 + TAB + 空格分隔 ids。 */
    private fun loadTokenizerGolden(model: String): List<Pair<String, IntArray>> {
        val out = ArrayList<Pair<String, IntArray>>()
        for (line in resource("tokenizer_golden_$model.txt").lineSequence()) {
            if (line.isEmpty() || line.startsWith("#")) continue
            val tab = line.lastIndexOf('\t')
            require(tab > 0) { "golden 行格式错误：$line" }
            val text = Json.parseToJsonElement(line.substring(0, tab)).jsonPrimitive.content
            out.add(text to parseIds(line.substring(tab + 1)))
        }
        return out
    }

    private fun diffHint(text: String, expected: IntArray, actual: IntArray): String {
        val common = minOf(expected.size, actual.size)
        var at = -1
        for (i in 0 until common) {
            if (expected[i] != actual[i]) {
                at = i
                break
            }
        }
        if (at < 0 && expected.size != actual.size) at = common
        fun around(a: IntArray): String = (maxOf(0, at - 4) until minOf(a.size, at + 5)).joinToString(" ") { "${a[it]}@$it" }
        return "文本=${JsonPrimitive(text)}（${text.length} chars） 首个差异@$at " +
            "expected[${expected.size}]=${around(expected)} actual[${actual.size}]=${around(actual)} " +
            "expectedFull=${expected.take(64)} actualFull=${actual.take(64)}"
    }

    // ---------------------------------------------------------------- 分词器对照

    private fun runTokenizerParity(model: String) {
        val path = tokenizerJson(model)
        val tokenizer = Audio8TokenizerSupport.load(path)
        val golden = loadTokenizerGolden(model)
        assertTrue("golden 样本过少", golden.size > 1000)
        var failures = 0
        val firstFailures = StringBuilder()
        for ((text, expected) in golden) {
            val actual = tokenizer.encode(text)
            if (!expected.contentEquals(actual)) {
                failures++
                if (failures <= 8) firstFailures.append("\n  ").append(diffHint(text, expected, actual))
            }
        }
        assertEquals("$model 与官方 tokenizers 结果不一致的样本数" + firstFailures, 0, failures)
        println("[tokenizer-parity] $model golden=${golden.size} mismatches=0")
    }

    @Test
    fun tokenizer01BMatchesOfficialTokenizers() = runTokenizerParity("0.1B")

    @Test
    fun tokenizer06BMatchesOfficialTokenizers() = runTokenizerParity("0.6B")

    // ---------------------------------------------------------------- 官方特殊串行为

    @Test
    fun specialAndAddedTokensFollowOfficialVocabulary() {
        val p01 = tokenizerJson("0.1B")
        val p06 = tokenizerJson("0.6B")
        val t01 = BpeTokenizer.fromFile(p01)
        val t06 = BpeTokenizer.fromFile(p06)

        // 0.1B：im_start / im_end / voice 是 added token；<|speaker:0|> 不是，走普通 BPE 切成 6 个 token。
        assertEquals(listOf(227, 13354, 709), t01.encode("<|im_start|>system\n").toList())
        assertEquals(listOf(228, 709), t01.encode("<|im_end|>\n").toList())
        assertEquals(listOf(65536), t01.encode("<|voice|>").toList())
        assertEquals(listOf(227, 3793, 709), t01.encode("<|im_start|>user\n").toList())
        assertEquals(listOf(227, 1148, 34524, 709, 65536), t01.encode("<|im_start|>assistant\n<|voice|>").toList())
        assertEquals(listOf(2802, 32966, 9151, 549, 539, 2290), t01.encode("<|speaker:0|>").toList())
        // 0.1B 里 "<s>"、"</s>"、"<unk>" 等 HF 常见 special 并不是 added token，也不是整词。
        assertEquals(listOf(551, 606, 553), t01.encode("<s>").toList())
        assertEquals(listOf(1512, 606, 553), t01.encode("</s>").toList())

        // 0.6B：added token 与 dense vocab 不重叠；<|voice|> 是 added token id 151673。
        assertEquals(listOf(151644, 8948, 198), t06.encode("<|im_start|>system\n").toList())
        assertEquals(listOf(151645, 198), t06.encode("<|im_end|>\n").toList())
        assertEquals(listOf(151673), t06.encode("<|voice|>").toList())
        assertEquals(listOf(151644, 872, 198), t06.encode("<|im_start|>user\n").toList())
        assertEquals(listOf(151644, 77091, 198, 151673), t06.encode("<|im_start|>assistant\n<|voice|>").toList())
        assertEquals(listOf(27, 91, 64476, 25, 15, 91, 29), t06.encode("<|speaker:0|>").toList())
        // 0.6B 的 <s>/</s>/<unk> 是普通 vocab 项但不在 added_tokens 里，按普通文本切分。
        assertEquals(listOf(522, 82, 29), t06.encode("</s>").toList())
        assertEquals(listOf(128243, 29), t06.encode("<unk>").toList())
        // 非 special 的 added token（如 <tool_call>）同样整块产出。
        val d06 = Json.parseToJsonElement(Files.readString(p06, Charsets.UTF_8)).jsonObject
        val added06 = d06.getValue("added_tokens").jsonArray.map { it.jsonObject }
        val toolCall = added06.first { it.getValue("content").jsonPrimitive.content == "<tool_call>" }
        assertFalse(toolCall.getValue("special").jsonPrimitive.booleanOrNull!!)
        assertEquals(listOf(toolCall.getValue("id").jsonPrimitive.int), t06.encode("<tool_call>").toList())
        assertEquals(3, t06.encode("x<tool_call>y").size)
        assertEquals(toolCall.getValue("id").jsonPrimitive.int, t06.encode("x<tool_call>y")[1])
    }

    @Test
    fun tokenizerIsDeterministicAndStateless() {
        val tok = BpeTokenizer.fromFile(tokenizerJson("0.1B"))
        val text = "Hello 你好 123 😀\n<|im_start|>user\n<|voice|>"
        val first = tok.encode(text)
        val second = tok.encode(text)
        assertArrayEquals(first, second)
        // 新实例结果一致。
        assertArrayEquals(first, BpeTokenizer.fromFile(tokenizerJson("0.1B")).encode(text))
        assertArrayEquals(IntArray(0), tok.encode(""))
        assertArrayEquals(IntArray(0), tok.encode(""))
    }

    // ---------------------------------------------------------------- Prompt 对照

    private fun runPromptGolden(model: String, semanticBegin: Int) {
        val path = tokenizerJson(model)
        val tokenizer = BpeTokenizer.fromFile(path)
        val doc = Json.parseToJsonElement(resource("prompt_golden_$model.json")).jsonObject
        val meta = doc.getValue("meta").jsonObject
        assertEquals(semanticBegin, meta.getValue("semantic_begin_id").jsonPrimitive.int)
        val samples = doc.getValue("samples").jsonArray.map { it.jsonObject }
        assertTrue(samples.size >= 40)
        val encoder = Audio8PromptEncoder(tokenizer, semanticBegin)
        var ok = 0
        var rejected = 0
        for (sample in samples) {
            val id = sample.getValue("id").jsonPrimitive.int
            val target = sample.getValue("target").jsonPrimitive.content
            val reference = sample.getValue("reference").jsonPrimitive.content
            val rows = sample.getValue("codes").jsonArray.map { row ->
                row.jsonArray.map { it.jsonPrimitive.int }.toIntArray()
            }.toTypedArray()
            val frames = sample.getValue("frames").jsonPrimitive.int
            assertEquals(frames, rows[0].size)
            val build = sample.getValue("build").jsonObject
            val expectedError = sample["expected_error"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull

            // 输入数组在 build 之后不能被改写。
            val snapshot = rows.map { it.copyOf() }.toTypedArray()
            // 0.6B 的 official prompt.py 不校验空 target（官方照常返回 ok）；0.1B runtime 版会抛 ValueError。
            // 任务要求 Kotlin 对「clean 后空 target」一律抛 IllegalArgumentException；其余情况与官方一致。
            val officialBuildOk = build.getValue("ok").jsonPrimitive.booleanOrNull == true
            val officialRaised = expectedError != null
            assertEquals("$model#$id golden build.ok 与 expected_error 应互斥", officialBuildOk, !officialRaised)
            val emptyTarget = sample.getValue("clean_target").jsonPrimitive.content.isEmpty()
            val kotlinShouldReject = emptyTarget
            if (officialRaised) assertTrue("$model#$id 官方拒绝的样本必须是空 target", emptyTarget)
            if (kotlinShouldReject) {
                var thrown: Throwable? = null
                try {
                    encoder.build(target, reference, rows)
                } catch (e: IllegalArgumentException) {
                    thrown = e
                }
                assertTrue("$model#$id clean 后 target 为空，Kotlin 必须抛 IllegalArgumentException，实际=$thrown", thrown != null)
                rejected++
            } else if (officialBuildOk) {
                // golden 的 build.shape 是官方返回数组的形状 [1, 11, T]（官方是 arr[newaxis]），
                // build.data 是取 [0] 之后的完整 (11, T) 数组。
                val shape = build.getValue("shape").jsonArray.map { it.jsonPrimitive.int }
                val expectedRows = build.getValue("data").jsonArray.map { row ->
                    row.jsonArray.map { it.jsonPrimitive.int }.toIntArray()
                }
                assertEquals("$model#$id golden 行数", 11, expectedRows.size)
                assertEquals("$model#$id golden 形状", listOf(1, 11, expectedRows[0].size), shape)
                val packed = encoder.build(target, reference, rows)
                assertEquals("$model#$id 行数", expectedRows.size, packed.size)
                for (k in 0..10) {
                    assertArrayEquals("$model#$id row$k 与官方不一致", expectedRows[k], packed[k])
                }
                // 额外不变量：rows 1..10 只是 codes 放在 [prefix.size, prefix.size+frames) 的零填充行。
                val prefixLen = encoder.sharedPrefixLength(reference, rows) -
                    tokenizer.encode("<|im_end|>\n").size - tokenizer.encode("<|im_start|>user\n").size - frames
                for (k in 1..10) {
                    for (col in 0 until expectedRows[0].size) {
                        val want = if (col >= prefixLen && col < prefixLen + frames) rows[k - 1][col - prefixLen] else 0
                        assertEquals("$model#$id packed[$k][$col]", want, packed[k][col])
                    }
                }
                // 语义 id = codes[0] + semanticBeginId。
                for (f in 0 until frames) assertEquals("$model#$id semantic[$f]", rows[0][f] + semanticBegin, packed[0][prefixLen + f])
                // row0 的 prefix 之后紧跟 suffix 的第一段 "<|im_end|>\n"。
                val suffixStart = prefixLen + frames
                val imEnd = tokenizer.encode("<|im_end|>\n")
                assertArrayEquals(imEnd, packed[0].copyOfRange(suffixStart, suffixStart + imEnd.size))
                ok++
            } else {
                error("$model#$id golden 状态无法归类：officialBuildOk=$officialBuildOk expectedError=$expectedError")
            }
            // 输入不被修改
            for (k in rows.indices) assertArrayEquals("$model#$id input modified row $k", snapshot[k], rows[k])
            // sharedPrefixLength 对照（官方对同一 reference/codes 算出）
            assertEquals(
                "$model#$id sharedPrefixLength",
                sample.getValue("shared_prefix_length").jsonPrimitive.int,
                encoder.sharedPrefixLength(reference, rows),
            )
            // clean / format 对照
            val cleanTarget = sample.getValue("clean_target").jsonPrimitive.content
            assertEquals("$model#$id cleanText(target)", cleanTarget, Audio8PromptEncoder.cleanText(target))
            val formatReference = sample.getValue("format_reference").jsonPrimitive.content
            assertEquals("$model#$id formatReferenceText", formatReference, Audio8PromptEncoder.formatReferenceText(reference))
        }
        assertEquals(
            "成功样本数（官方 ok 且 target 非空）",
            samples.count {
                it.getValue("build").jsonObject.getValue("ok").jsonPrimitive.booleanOrNull == true &&
                    it.getValue("clean_target").jsonPrimitive.content.isNotEmpty()
            },
            ok,
        )
        assertEquals("拒绝样本数", samples.size - ok, rejected)
        assertEquals("空 target 样本数", samples.count { it.getValue("clean_target").jsonPrimitive.content.isEmpty() }, rejected)
        assertTrue("应包含空 target 的拒绝样本", rejected >= 2)
        println("[prompt-parity] $model samples=${samples.size} ok=$ok rejected=$rejected")
    }

    @Test
    fun promptEncoder01BMatchesOfficialPromptBuilder() = runPromptGolden("0.1B", 65537)

    @Test
    fun promptEncoder06BMatchesOfficialPromptBuilder() = runPromptGolden("0.6B", 151678)

    // ---------------------------------------------------------------- 不依赖词表的纯逻辑测试

    @Test
    fun cleanTextMatchesOfficialWhitespaceAndCategoryRules() {
        // 空白归一化与 trim
        assertEquals("", Audio8PromptEncoder.cleanText(""))
        assertEquals("", Audio8PromptEncoder.cleanText(" \t\n\u00a0\u3000 "))
        assertEquals("hello world", Audio8PromptEncoder.cleanText("  hello \n\t world  "))
        assertEquals("a b", Audio8PromptEncoder.cleanText("a\u00a0b"))
        assertEquals("a b", Audio8PromptEncoder.cleanText("a\u3000b"))
        // 控制字符 / 格式字符删除（不产生空格）
        assertEquals("abc", Audio8PromptEncoder.cleanText("a\u0000\u0007b\u200b\u007fc"))
        assertEquals("ab", Audio8PromptEncoder.cleanText("a\u200b\u00ad\ufeff\u2060b"))
        // CJK 之间的换行类空白整体删除
        assertEquals("你好世界", Audio8PromptEncoder.cleanText("你好\n世界"))
        assertEquals("你好世界", Audio8PromptEncoder.cleanText("你好 \r\n\u2028 世界"))
        assertEquals("你好世界", Audio8PromptEncoder.cleanText("你好\u0085世界"))
        assertEquals("你好世界", Audio8PromptEncoder.cleanText("你好\u2029世界"))
        // 换行两侧都是 CJK 时删掉换行；与外部 ASCII 词之间的普通空格保留
        assertEquals("你好世界 abc", Audio8PromptEncoder.cleanText("你好\n世界 abc"))
        assertEquals("abc 你好世界", Audio8PromptEncoder.cleanText("abc 你好\n世界"))
        assertEquals("你好 世界", Audio8PromptEncoder.cleanText("你好\u3000世界")) // 无换行类 → 空格
        // 不含换行类的空白即使两侧是 CJK 也替换为空格
        assertEquals("你 好", Audio8PromptEncoder.cleanText("你\u00a0好"))
        // 全角标点在 CJK 范围内
        assertEquals("你好！世界", Audio8PromptEncoder.cleanText("你好！\n世界"))
        // emoji 属于增补平面，不是 C 类，不能因代理项被删
        assertEquals("😀 你好 😀", Audio8PromptEncoder.cleanText("  😀  你好  😀 "))
        assertEquals("😀 😀", Audio8PromptEncoder.cleanText("😀\n😀"))
        // 换行夹在 emoji 与中文之间：一侧非 CJK → 空格
        assertEquals("😀 中文", Audio8PromptEncoder.cleanText("😀\n中文"))
        assertEquals("中文 😀", Audio8PromptEncoder.cleanText("中文\n😀"))
        // Python 3.12 (Unicode 15) 已分配而 JDK 17 视为 UNASSIGNED 的字符要保留（不能当作 C 类删除）。
        // 例：U+1E030 MODIFIER LETTER CYRILLIC SMALL A（Lm，UTF-16 D838 DC30）、U+0870（Lo）、U+9FFD（Lo）。
        assertEquals("中\uD838\uDC30文", Audio8PromptEncoder.cleanText("中\uD838\uDC30文"))
        assertEquals("a\uD838\uDC30b", Audio8PromptEncoder.cleanText("a\uD838\uDC30b"))
        assertEquals("\u0870\u9FFD", Audio8PromptEncoder.cleanText("\u0870\u9FFD"))
        // 真实未分配 / 私用区 / 孤立代理项仍删除
        assertEquals("ab", Audio8PromptEncoder.cleanText("a\uE000b"))
        assertEquals("ab", Audio8PromptEncoder.cleanText("a\u0378b")) // U+0378 未分配
        assertEquals("ab", Audio8PromptEncoder.cleanText("a\uD800b")) // 孤立代理项：Java 类别 SURROGATE
        // 规范化：cleanText 不做 NFC（那是 tokenizer 的 normalizer 负责）
        assertEquals("e\u0301", Audio8PromptEncoder.cleanText("e\u0301"))
    }

    @Test
    fun formatReferenceTextPrependsSpeakerWhenMissing() {
        assertEquals("<|speaker:0|>你好", Audio8PromptEncoder.formatReferenceText("  你好  "))
        assertEquals("<|speaker:0|>", Audio8PromptEncoder.formatReferenceText(""))
        assertEquals("<|speaker:0|>", Audio8PromptEncoder.formatReferenceText(" \u200b "))
        assertEquals("已有<|speaker:3|>标签", Audio8PromptEncoder.formatReferenceText("已有<|speaker:3|>标签"))
        assertEquals("<|speaker:12|>ref", Audio8PromptEncoder.formatReferenceText("  <|speaker:12|>ref "))
        // Unicode Nd 数字（Python \d 与 Java 默认 \d 的差异块也要识别为已有标签，不能再补 <|speaker:0|>）
        assertEquals("<|speaker:\u0661\u0662|>x", Audio8PromptEncoder.formatReferenceText("<|speaker:\u0661\u0662|>x"))
        assertEquals("<|speaker:\uD807\uDF50|>x", Audio8PromptEncoder.formatReferenceText("<|speaker:\uD807\uDF50|>x")) // U+11F50 KAWI DIGIT ZERO
        assertEquals("<|speaker:\uD81A\uDEC0|>x", Audio8PromptEncoder.formatReferenceText("<|speaker:\uD81A\uDEC0|>x")) // U+16AC0 TANGSA DIGIT ZERO
        assertEquals("<|speaker:\uD839\uDCF0|>x", Audio8PromptEncoder.formatReferenceText("<|speaker:\uD839\uDCF0|>x")) // U+1E4F0 NAG MUNDARI DIGIT ZERO
        // 不完整 / 非数字标签 → 仍补前缀
        assertEquals("<|speaker:0|><|speaker:|>x", Audio8PromptEncoder.formatReferenceText("<|speaker:|>x"))
        assertEquals("<|speaker:0|><|speaker:0|", Audio8PromptEncoder.formatReferenceText("<|speaker:0|"))
        assertEquals("<|speaker:0|><|SPEAKER:1|>", Audio8PromptEncoder.formatReferenceText("<|SPEAKER:1|>"))
    }
}

/** 通过公开工厂加载，顺带验证 Audio8Text 的大门。 */
private object Audio8TokenizerSupport {
    fun load(path: Path): Audio8Tokenizer = Audio8Text.loadTokenizer(path)
}
