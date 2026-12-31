package com.audio8.tts.engine

/**
 * `Audio8PromptEncoder.cleanText` 使用的「Python 已分配但 JDK 17 视为 UNASSIGNED」码点表。
 *
 * Python 3.12.9（Unicode 15.0.0）的 `unicodedata.category(ch).startswith("C")` 判定与
 * JDK 17 的 `Character.getType` 逐码点对照（0..0x10FFFF，除代理项）后只有一处方向不一致：
 * 有 5318 个码点在 Unicode 15 中已被分配（类别 L/M/N/P/S），但 Java 17 的 Unicode 13 表里还是
 * UNASSIGNED(0)，会被误判为 C 类而删除。反方向（Python 判 C 而 Java 不判 C）实测为 0。
 * 因此 [isPythonAssigned] 只需在 Java 返回 UNASSIGNED 时排除这些码点。
 *
 * 数据为实测得到的闭区间表（十六进制码点，空格分隔；单值写作一个数）。
 */
internal object Audio8PromptEncoderUnicodeData {
    /** Unicode 15.0 已分配、Java 17 仍为 UNASSIGNED 的码点区间。 */
    private val PYTHON_ASSIGNED_BEYOND_JAVA: String =
        "61d 870-88e 898-89f 8b5 8c8-8d2 c3c c5d cdd cf3 ece 170d 1715 171f 180f 1ac1-1ace 1b4c 1b7d-1b7e 1dfa " +
        "20c0 2c2f 2c5f 2e53-2e5d 9ffd-9fff a7c0-a7c1 a7d0-a7d1 a7d3 a7d5-a7d9 a7f2-a7f4 fbc2 fd40-fd4f fdcf " +
        "fdfe-fdff 10570-1057a 1057c-1058a 1058c-10592 10594-10595 10597-105a1 105a3-105b1 105b3-105b9 " +
        "105bb-105bc 10780-10785 10787-107b0 107b2-107ba 10efd-10eff 10f70-10f89 11070-11075 110c2 1123f-11241 " +
        "116b9 11740-11746 11ab0-11abf 11b00-11b09 11f00-11f10 11f12-11f3a 11f3e-11f59 12f90-12ff2 1342f " +
        "13440-13455 16a70-16abe 16ac0-16ac9 1aff0-1aff3 1aff5-1affb 1affd-1affe 1b11f-1b122 1b132 1b155 " +
        "1cf00-1cf2d 1cf30-1cf46 1cf50-1cfc3 1d1e9-1d1ea 1d2c0-1d2d3 1df00-1df1e 1df25-1df2a 1e030-1e06d 1e08f " +
        "1e290-1e2ae 1e4d0-1e4f9 1e7e0-1e7e6 1e7e8-1e7eb 1e7ed-1e7ee 1e7f0-1e7fe 1f6dc-1f6df 1f774-1f776 " +
        "1f77b-1f77f 1f7d9 1f7f0 1f979 1f9cc 1fa75-1fa77 1fa7b-1fa7c 1fa87-1fa88 1faa9-1faaf 1fab7-1fabd 1fabf " +
        "1fac3-1fac5 1face-1facf 1fad7-1fadb 1fae0-1fae8 1faf0-1faf8 2a6de-2a6df 2b735-2b739 31350-323af "
    /** 排序后的闭区间起点，长度与 [RANGE_ENDS] 相同。 */
    private val RANGE_STARTS: IntArray = starts()

    private val RANGE_ENDS: IntArray = ends()

    private fun starts(): IntArray = parse(0)

    private fun ends(): IntArray = parse(1)

    private fun parse(which: Int): IntArray {
        val tokens = PYTHON_ASSIGNED_BEYOND_JAVA.trim().split(Regex("\\s+"))
        val out = IntArray(tokens.size)
        for (i in tokens.indices) {
            val token = tokens[i]
            out[i] = if (which == 0) {
                val dash = token.indexOf('-')
                (if (dash < 0) token else token.substring(0, dash)).toInt(16)
            } else {
                val dash = token.indexOf('-')
                (if (dash < 0) token else token.substring(dash + 1)).toInt(16)
            }
        }
        return out
    }

    /** 该码点是否在表中（二分查找，约 102 个区间）。 */
    fun isPythonAssigned(codePoint: Int): Boolean {
        val starts = RANGE_STARTS
        var lo = 0
        var hi = starts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                codePoint < starts[mid] -> hi = mid - 1
                codePoint > RANGE_ENDS[mid] -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }
}
