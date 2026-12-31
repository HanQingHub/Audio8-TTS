package com.audio8.tts.audio

/**
 * Professional tone-shaping presets layered on top of the synthesized voice.
 *
 * Each preset is a short cascade of RBJ biquad sections (low shelf / peak / high shelf / high-pass).
 * [NATURAL] is an empty chain and therefore an exact bypass. Bands are expressed for any sample rate:
 * [ToneEqualizer] recomputes coefficients for the actual output rate.
 */
enum class TonePreset(
    val id: String,
    val label: String,
    val hint: String,
    val bands: List<ToneBand>,
) {
    NATURAL("natural", "自然", "原始声线", emptyList()),

    WARM(
        "warm", "温暖", "厚实松弛，近耳耐听",
        listOf(
            ToneBand(ToneBand.Kind.LOW_SHELF, 190f, 2.6f, 0.70f),
            ToneBand(ToneBand.Kind.PEAK, 380f, 0.8f, 0.90f),
            ToneBand(ToneBand.Kind.HIGH_SHELF, 5200f, -2.2f, 0.70f),
        ),
    ),

    CLEAR(
        "clear", "清晰", "中高频更透，咬字利落",
        listOf(
            ToneBand(ToneBand.Kind.LOW_SHELF, 140f, -1.4f, 0.70f),
            ToneBand(ToneBand.Kind.PEAK, 3100f, 2.4f, 0.85f),
            ToneBand(ToneBand.Kind.HIGH_SHELF, 7200f, 1.2f, 0.70f),
        ),
    ),

    DEEP(
        "deep", "低沉", "胸腔共鸣更厚，沉稳克制",
        listOf(
            ToneBand(ToneBand.Kind.LOW_SHELF, 170f, 3.8f, 0.70f),
            ToneBand(ToneBand.Kind.PEAK, 420f, 1.0f, 0.85f),
            ToneBand(ToneBand.Kind.HIGH_SHELF, 4200f, -3.2f, 0.70f),
        ),
    ),

    BRIGHT(
        "bright", "明亮", "高频通透，轻盈有空气感",
        listOf(
            ToneBand(ToneBand.Kind.LOW_SHELF, 150f, -1.0f, 0.70f),
            ToneBand(ToneBand.Kind.PEAK, 4300f, 1.6f, 0.85f),
            ToneBand(ToneBand.Kind.HIGH_SHELF, 6800f, 3.6f, 0.70f),
        ),
    );

    companion object {
        fun fromId(id: String?): TonePreset = entries.firstOrNull { it.id == id } ?: NATURAL
    }
}

/** One equalizer band: gain in dB and Q (shelf slope) as defined by the RBJ audio EQ cookbook. */
data class ToneBand(
    val kind: Kind,
    val freqHz: Float,
    val gainDb: Float,
    val q: Float,
) {
    enum class Kind { LOW_SHELF, PEAK, HIGH_SHELF, HIGH_PASS }
}
