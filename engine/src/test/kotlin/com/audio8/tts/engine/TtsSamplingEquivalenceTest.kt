package com.audio8.tts.engine

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.SplittableRandom

/** Verifies the optimized sampler is bit-for-bit identical to the original formulation. */
class TtsSamplingEquivalenceTest {
    private fun legacySample(
        logits: FloatArray,
        temperature: Double,
        topP: Double,
        topK0: Int,
        rng: SplittableRandom,
        gumbelStyle: Boolean,
    ): Int {
        val n = logits.size
        val gumbel = gumbelStyle
        val temperature = Math.max(temperature, 1e-5)
        val topP = if (gumbel) topP.coerceIn(1e-5, 1.0) else topP
        val topK = if (gumbel) topK0.coerceIn(1, n) else topK0
        val order = IntArray(n) { it }
        // simple stable sort matching original merge sort semantics
        val sorted = (0 until n).sortedWith { ia, ib ->
            val a = logits[ia]; val b = logits[ib]
            if (a > b) {
                -1
            } else if (a < b) {
                1
            } else {
                val c = java.lang.Float.floatToRawIntBits(b).compareTo(java.lang.Float.floatToRawIntBits(a))
                if (c != 0) c else ia.compareTo(ib)
            }
        }
        val maxValue = logits[sorted[0]].toDouble()
        val base = DoubleArray(n)
        var baseSum = 0.0
        for (rank in 0 until n) {
            val p = Math.exp(logits[sorted[rank]].toDouble() - maxValue)
            base[rank] = p
            baseSum += p
        }
        val masked = DoubleArray(n) { logits[it].toDouble() }
        var running = 0.0
        for (rank in 0 until n) {
            running += base[rank] / baseSum
            if (rank >= 1 && (running > topP || rank >= topK)) masked[sorted[rank]] = Double.NEGATIVE_INFINITY
        }
        var maxScaled = Double.NEGATIVE_INFINITY
        for (i in 0 until n) {
            val scaled = masked[i] / temperature
            if (scaled > maxScaled) maxScaled = scaled
        }
        val probs = DoubleArray(n)
        var probSum = 0.0
        for (i in 0 until n) {
            val e = if (masked[i] == Double.NEGATIVE_INFINITY) 0.0 else Math.exp(masked[i] / temperature - maxScaled)
            probs[i] = e; probSum += e
        }
        for (i in 0 until n) probs[i] /= probSum
        var bestIndex = 0
        var bestScore = Double.NEGATIVE_INFINITY
        for (i in 0 until n) {
            val score: Double
            if (gumbel) {
                val u = rng.nextDouble().coerceIn(1e-12, 1.0 - 1e-12)
                val g = -Math.log(-Math.log(u))
                score = Math.log(probs[i].coerceIn(1e-300, 1.0)) + g
            } else {
                val noise = -Math.log(rng.nextDouble().coerceIn(1e-12, 1.0))
                score = probs[i] / noise
            }
            if (i == 0 || score > bestScore) { bestIndex = i; bestScore = score }
        }
        return bestIndex
    }

    @Test
    fun matchesLegacyForRandomDistributions() {
        val gen = SplittableRandom(2024)
        for (trial in 0 until 300) {
            val n = listOf(5, 16, 50, 512, 4096)[trial % 5]
            val logits = FloatArray(n) { (gen.nextDouble() * 20.0 - 10.0).toFloat() }
            if (trial % 7 == 0) logits[gen.nextInt(n)] = Float.NEGATIVE_INFINITY
            val temp = listOf(0.3, 0.7, 1.0, 1.5, 2.0)[trial % 5]
            val topP = listOf(0.5, 0.9, 1.0)[trial % 3]
            val topK = listOf(1, 5, 50, 200)[trial % 4]
            for (gumbel in listOf(false, true)) {
                val seed = gen.nextLong()
                val rngA = SplittableRandom(seed)
                val rngB = SplittableRandom(seed)
                val expected = legacySample(logits, temp, topP, topK, rngA, gumbel)
                val actual = TtsSampling.sample(logits, temp, topP, topK, rngB, gumbel)
                assertEquals("trial=$trial n=$n temp=$temp topP=$topP topK=$topK gumbel=$gumbel", expected, actual)
                assertEquals("rng consumed", rngA.nextLong(), rngB.nextLong())
            }
        }
    }
}
