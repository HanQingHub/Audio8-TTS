package com.audio8.tts.engine

import java.util.SplittableRandom

/**
 * Reproducible token sampling for both official preview runtimes.
 *
 * The stochastic stream is Java's [SplittableRandom] (SplitMix64), seeded with the request seed
 * widened to 64 bits. It is fully deterministic for a fixed seed / request on the JVM, but it is
 * NOT bit-compatible with numpy's `default_rng(seed)` (PCG64), so token ids can differ from the
 * Python reference for the same numeric seed while following the same distribution and algorithm.
 *
 * Scratch arrays are reused per thread; the returned token and the random draws are identical to
 * the earlier list-sorting implementation (stable descending order by logit, ties by ascending
 * index).
 */
internal object TtsSampling {
    private class Scratch {
        var order = IntArray(0)
        var tmp = IntArray(0)
        var base = DoubleArray(0)
        var masked = DoubleArray(0)
        var probs = DoubleArray(0)

        fun ensure(n: Int) {
            if (order.size < n) {
                order = IntArray(n)
                tmp = IntArray(n)
            }
            if (base.size < n) {
                base = DoubleArray(n)
                masked = DoubleArray(n)
                probs = DoubleArray(n)
            }
        }
    }

    private val scratch = ThreadLocal.withInitial { Scratch() }

    /**
     * Official `_sample` (both runtimes). `gumbelStyle=false` follows the 0.6B runtime:
     * `noise = -log(clip(u, 1e-12, 1)); argmax(probs / noise)`.
     * `gumbelStyle=true` follows the 0.1B runtime:
     * `gumbel = -log(-log(clip(u, 1e-12, 1-1e-12))); argmax(log(clip(probs, 1e-300, 1)) + gumbel)`.
     * `logits` may contain -inf for masked entries; every other value must be finite.
     */
    fun sample(logits: FloatArray, temperature: Double, topP: Double, topK: Int, rng: SplittableRandom, gumbelStyle: Boolean): Int {
        val n = logits.size
        if (n == 0) throw EngineException("模型返回空 logits")
        var finite = 0
        for (v in logits) {
            if (v.isNaN() || v == Float.POSITIVE_INFINITY) throw EngineException("模型返回的 logits 含 NaN/+Inf")
            if (v != Float.NEGATIVE_INFINITY) finite++
        }
        if (finite == 0) throw EngineException("模型返回的 logits 全部为 -Inf")
        val temperature = Math.max(temperature, 1e-5)
        val topP = if (gumbelStyle) topP.coerceIn(1e-5, 1.0) else topP
        val topK = if (gumbelStyle) topK.coerceIn(1, n) else topK

        val s = scratch.get()
        s.ensure(n)
        val order = s.order
        val tmp = s.tmp
        for (i in 0 until n) order[i] = i
        // Stable bottom-up merge sort by descending logit value (Float.compare order: +0.0 before -0.0).
        var width = 1
        while (width < n) {
            var start = 0
            while (start < n) {
                val mid = minOf(start + width, n)
                val end = minOf(start + 2 * width, n)
                var l = start
                var r = mid
                var k = start
                while (l < mid && r < end) {
                    val a = logits[order[l]]
                    val b = logits[order[r]]
                    val leftFirst = a > b || (a == b && java.lang.Float.floatToRawIntBits(a) >= java.lang.Float.floatToRawIntBits(b))
                    tmp[k++] = if (leftFirst) order[l++] else order[r++]
                }
                while (l < mid) tmp[k++] = order[l++]
                while (r < end) tmp[k++] = order[r++]
                start += 2 * width
            }
            System.arraycopy(tmp, 0, order, 0, n)
            width = width shl 1
        }

        val maxValue = logits[order[0]].toDouble()
        val base = s.base
        var baseSum = 0.0
        for (rank in 0 until n) {
            val p = Math.exp(logits[order[rank]].toDouble() - maxValue)
            base[rank] = p
            baseSum += p
        }
        // Nucleus prefix: ranks >= keepCount are masked out. Walking the cumulative mass stops at
        // the first rank that crosses top-p / top-k (same predicate and order as the full loop).
        var keepCount = n
        var running = 0.0
        for (rank in 0 until n) {
            running += base[rank] / baseSum
            if (rank >= 1 && (running > topP || rank >= topK)) {
                keepCount = rank
                break
            }
        }
        val probs = s.probs
        java.util.Arrays.fill(probs, 0, n, 0.0)
        // maxScaled only ranges over the unmasked prefix; masked entries are -inf in the original
        // formulation and cannot influence the scaled maximum.
        var maxScaled = Double.NEGATIVE_INFINITY
        for (rank in 0 until keepCount) {
            val scaled = logits[order[rank]].toDouble() / temperature
            if (scaled > maxScaled) maxScaled = scaled
        }
        if (maxScaled == Double.NEGATIVE_INFINITY) throw EngineException("采样候选全部被过滤")
        for (rank in 0 until keepCount) {
            probs[order[rank]] = Math.exp(logits[order[rank]].toDouble() / temperature - maxScaled)
        }
        var probSum = 0.0
        for (i in 0 until n) probSum += probs[i]
        if (!(probSum > 0.0) || probSum.isInfinite()) throw EngineException("采样概率计算失败 (sum=$probSum)")
        for (i in 0 until n) probs[i] /= probSum

        var bestIndex = 0
        var bestScore = Double.NEGATIVE_INFINITY
        for (i in 0 until n) {
            // Every index consumes exactly one draw, preserving the RNG stream of the original
            // formulation even for masked candidates (whose probability is 0).
            val u = rng.nextDouble().coerceIn(1e-12, if (gumbelStyle) 1.0 - 1e-12 else 1.0)
            if (probs[i] <= 0.0) continue
            val score: Double
            if (gumbelStyle) {
                val gumbel = -Math.log(-Math.log(u))
                score = Math.log(probs[i].coerceIn(1e-300, 1.0)) + gumbel
            } else {
                val noise = -Math.log(u)
                score = probs[i] / noise
            }
            if (i == 0 || score > bestScore) {
                bestIndex = i
                bestScore = score
            }
        }
        return bestIndex
    }
}
