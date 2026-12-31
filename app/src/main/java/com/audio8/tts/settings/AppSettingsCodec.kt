package com.audio8.tts.settings

import com.audio8.tts.audio.TonePreset
import com.audio8.tts.ui.AppSettings
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.InferenceBackendOption
import com.audio8.tts.ui.QuantizationOption
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Raised for any settings JSON that is malformed or fails strict validation. The message is
 * user-presentable Chinese text listing every problem found.
 */
class SettingsValidationException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/**
 * Result of decoding a settings JSON document.
 *
 * @property settings the validated advanced parameters.
 * @property model optional model selection stored alongside the parameters; null when the
 *   document had no `model` field (or `"auto"`), meaning "follow the recommendation".
 */
data class StoredSettings(
    val settings: AppSettings,
    val model: Audio8ModelId? = null,
)

/**
 * Pure-Kotlin codec for the advanced settings persisted by the app (`AppSettings` from the UI
 * contract) plus an optional model selection.
 *
 * ## Wire format (schemaVersion 2)
 * A single flat JSON object in UTF-8:
 * ```
 * {
 *   "schemaVersion": 2,
 *   "model": "0.1B",              // optional: "0.1B" | "0.6B" | "auto"; omitted when not selected
 *   "backend": "cpu",             // "cpu" | "nnapi"
 *   "quantization": "auto",       // "auto" | "int8" | "int4"
 *   "threads": 4,                 // integer 1..8
 *   "sampleRate": 44100,          // one of 16000, 24000, 44100, 48000
 *   "speechRate": 1.0,            // number 0.5..2.0
 *   "pitchSemitones": 0.0,        // number -12..12
 *   "temperature": 0.7,           // number 0.10..2.0
 *   "topP": 0.9,                  // number 0.05..1.0
 *   "topK": 50,                   // integer 1..200
 *   "repetitionPenalty": 1.0,     // number 0.80..2.0
 *   "seed": 42,                   // integer 0..4294967295
 *   "chunkFrames": 24,            // integer 4..128
 *   "streaming": false,           // boolean
 *   "volumeNormalization": true,  // boolean
 *   "tone": "natural",            // "natural" | "warm" | "clear" | "deep" | "bright"
 *   "maxFrames": 256              // integer 32..1024 (maps to SynthesisRequest.maxNewTokens)
 * }
 * ```
 * Field names mirror `com.audio8.tts.ui.AppSettings`; `speechRate` is the engine's speed
 * multiplier and `maxFrames` is the engine's `maxNewTokens`.
 *
 * ## Versioning
 * [SCHEMA_VERSION] is 2. Documents with `schemaVersion: 1` (exported before the `tone` field
 * existed) are still accepted; they may omit `tone`, which then defaults to `"natural"`. When
 * `tone` is present in a v1 document it is validated exactly like in v2. [encode] always emits v2.
 *
 * ## Strictness
 * - **Unknown fields are rejected** (error lists them), so typos and files from newer schema
 *   versions never silently lose data.
 * - **All fields except `model` are required** (and `tone` is optional only for v1); missing
 *   fields are rejected and listed. There is no implicit defaulting on decode — use [clamp] on
 *   defaults only for non-JSON sources.
 * - **Types are strict**: integer fields require a JSON number whose value is a whole number in
 *   the field's range (`4`, `4.0` and `4e0` are accepted; `"4"`, `4.5`, `true` and `null` are
 *   rejected). Floats must be finite JSON numbers, booleans must be JSON booleans, enums must be
 *   the exact lowercase strings above. `null` is rejected for every field except `model`.
 * - **Ranges are validated, never silently fixed**: out-of-range values make decode fail with a
 *   message naming the field and the allowed range. [clamp] is the explicit opt-in sanitizer.
 * - `schemaVersion` must be the integer [SCHEMA_VERSION] (or [LEGACY_SCHEMA_VERSION]); any other
 *   value is rejected.
 *
 * [encode] emits canonical compact JSON with a fixed field order and always includes
 * `schemaVersion`. [encode] does not validate first; pass valid settings (UI values should go
 * through [clamp]).
 */
object AppSettingsCodec {
    const val SCHEMA_VERSION: Int = 2

    /** Previous schema version, still accepted on import (missing `tone` means natural). */
    const val LEGACY_SCHEMA_VERSION: Int = 1

    /** Output rates accepted by the schema. 44100 is the native model rate; others are post-processing. */
    val SAMPLE_RATES: List<Int> = listOf(16000, 24000, 44100, 48000)

    const val MIN_THREADS: Int = 1
    const val MAX_THREADS: Int = 8
    const val MIN_SPEECH_RATE: Float = 0.5f
    const val MAX_SPEECH_RATE: Float = 2.0f
    const val MIN_PITCH_SEMITONES: Float = -12f
    const val MAX_PITCH_SEMITONES: Float = 12f
    const val MIN_TEMPERATURE: Float = 0.10f
    const val MAX_TEMPERATURE: Float = 2.0f
    const val MIN_TOP_P: Float = 0.05f
    const val MAX_TOP_P: Float = 1.0f
    const val MIN_TOP_K: Int = 1
    const val MAX_TOP_K: Int = 200
    const val MIN_REPETITION_PENALTY: Float = 0.80f
    const val MAX_REPETITION_PENALTY: Float = 2.0f
    const val MIN_SEED: Long = 0L
    const val MAX_SEED: Long = 4_294_967_295L
    const val MIN_CHUNK_FRAMES: Int = 4
    const val MAX_CHUNK_FRAMES: Int = 128
    const val MIN_MAX_FRAMES: Int = 32
    const val MAX_MAX_FRAMES: Int = 1024

    const val KEY_SCHEMA_VERSION = "schemaVersion"
    const val KEY_MODEL = "model"

    /** Every recognised key, in canonical encode order. */
    val ALL_KEYS: List<String> = listOf(
        KEY_SCHEMA_VERSION, KEY_MODEL, "backend", "quantization", "threads", "sampleRate",
        "speechRate", "pitchSemitones", "temperature", "topP", "topK", "repetitionPenalty",
        "seed", "chunkFrames", "streaming", "volumeNormalization", "tone", "maxFrames",
    )

    /** Keys required in every document (current and legacy) besides the optional model. */
    private val REQUIRED_KEYS: List<String> = ALL_KEYS.filter { it != KEY_MODEL }
    private val LEGACY_REQUIRED_KEYS: List<String> = REQUIRED_KEYS.filter { it != "tone" }

    private val parser = Json {
        isLenient = false
        allowTrailingComma = false
        allowComments = false
    }

    // -----------------------------------------------------------------------------------------
    // Encoding
    // -----------------------------------------------------------------------------------------

    /**
     * Encodes [settings] as canonical schemaVersion 1 JSON. [model] is included as `"0.1B"` or
     * `"0.6B"` when non-null and omitted otherwise.
     */
    fun encode(settings: AppSettings, model: Audio8ModelId? = null): String {
        val obj = buildJsonObject {
            put(KEY_SCHEMA_VERSION, SCHEMA_VERSION)
            if (model != null) put(KEY_MODEL, modelWire(model))
            put("backend", backendWire(settings.backend))
            put("quantization", quantizationWire(settings.quantization))
            put("threads", settings.threads)
            put("sampleRate", settings.sampleRate)
            put("speechRate", settings.speechRate)
            put("pitchSemitones", settings.pitchSemitones)
            put("temperature", settings.temperature)
            put("topP", settings.topP)
            put("topK", settings.topK)
            put("repetitionPenalty", settings.repetitionPenalty)
            put("seed", settings.seed)
            put("chunkFrames", settings.chunkFrames)
            put("streaming", settings.streaming)
            put("volumeNormalization", settings.volumeNormalization)
            put("tone", toneWire(settings.tone))
            put("maxFrames", settings.maxFrames)
        }
        return parser.encodeToString(JsonObject.serializer(), obj)
    }

    // -----------------------------------------------------------------------------------------
    // Decoding (strict)
    // -----------------------------------------------------------------------------------------

    /**
     * Strictly decodes and validates [json]. Never throws: failures are returned as
     * [Result.failure] wrapping [SettingsValidationException].
     */
    fun decode(json: String): Result<StoredSettings> = try {
        Result.success(decodeOrThrow(json))
    } catch (e: SettingsValidationException) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(SettingsValidationException("设置 JSON 解析失败：${e.message ?: e.javaClass.simpleName}", e))
    }

    /** Convenience for callers that only need the parameters. */
    fun decodeSettings(json: String): Result<AppSettings> = decode(json).map { it.settings }

    /** Strict decode that throws [SettingsValidationException] with a user-presentable message. */
    fun decodeOrThrow(json: String): StoredSettings {
        val root: JsonElement = try {
            parser.parseToJsonElement(json)
        } catch (e: SerializationException) {
            throw SettingsValidationException("设置 JSON 不是合法的 JSON：${e.message ?: "格式错误"}", e)
        }
        if (root !is JsonObject) {
            throw SettingsValidationException("设置 JSON 顶层必须是对象，实际为 ${kindOf(root)}")
        }
        val errors = ArrayList<String>()

        // Unknown keys.
        val unknown = root.keys.filter { it !in ALL_KEYS }
        if (unknown.isNotEmpty()) errors += "未知字段：${unknown.joinToString()}"

        // schemaVersion (1 = legacy without `tone`; 2 = current).
        val version = root.intField(KEY_SCHEMA_VERSION, errors)
        val legacy = version == LEGACY_SCHEMA_VERSION
        if (version != null && version != SCHEMA_VERSION && version != LEGACY_SCHEMA_VERSION) {
            errors += "不支持的 schemaVersion=$version（仅支持 $LEGACY_SCHEMA_VERSION 与 $SCHEMA_VERSION）"
        }
        val requiredKeys = if (legacy) LEGACY_REQUIRED_KEYS else REQUIRED_KEYS
        val missing = requiredKeys.filter { it !in root.keys }
        if (missing.isNotEmpty()) errors += "缺少必填字段：${missing.joinToString()}"

        // Optional model.
        var model: Audio8ModelId? = null
        val modelEl = root[KEY_MODEL]
        if (modelEl != null && modelEl !is JsonNull) {
            val s = root.stringField(KEY_MODEL, errors)
            if (s != null) {
                model = when (s) {
                    "0.1B" -> Audio8ModelId.PREVIEW_0_1B
                    "0.6B" -> Audio8ModelId.PREVIEW_0_6B
                    "auto" -> null
                    else -> {
                        errors += "字段 model 只能是 \"0.1B\"、\"0.6B\" 或 \"auto\"，实际为 \"$s\""
                        null
                    }
                }
            }
        }

        // Enums.
        val backendStr = root.stringField("backend", errors)
        val backend = when (backendStr) {
            null -> null
            "cpu" -> InferenceBackendOption.CPU
            "nnapi" -> InferenceBackendOption.NNAPI
            else -> {
                errors += "字段 backend 只能是 \"cpu\" 或 \"nnapi\"，实际为 \"$backendStr\""
                null
            }
        }
        val quantStr = root.stringField("quantization", errors)
        val quantization = when (quantStr) {
            null -> null
            "auto" -> QuantizationOption.AUTO
            "int8" -> QuantizationOption.INT8
            "int4" -> QuantizationOption.INT4
            else -> {
                errors += "字段 quantization 只能是 \"auto\"、\"int8\" 或 \"int4\"，实际为 \"$quantStr\""
                null
            }
        }
        val toneStr = root.stringField("tone", errors)
        val tone = when {
            toneStr == null -> null
            else -> TonePreset.entries.firstOrNull { it.id == toneStr } ?: run {
                errors += "字段 tone 只能是 ${TonePreset.entries.joinToString("、") { "\"${it.id}\"" }}，实际为 \"$toneStr\""
                null
            }
        }

        // Numbers and booleans.
        val threads = root.intField("threads", errors)
        val sampleRate = root.intField("sampleRate", errors)
        val speechRate = root.floatField("speechRate", errors)
        val pitch = root.floatField("pitchSemitones", errors)
        val temperature = root.floatField("temperature", errors)
        val topP = root.floatField("topP", errors)
        val topK = root.intField("topK", errors)
        val repetitionPenalty = root.floatField("repetitionPenalty", errors)
        val seed = root.longField("seed", errors)
        val chunkFrames = root.intField("chunkFrames", errors)
        val streaming = root.boolField("streaming", errors)
        val volumeNormalization = root.boolField("volumeNormalization", errors)
        val maxFrames = root.intField("maxFrames", errors)

        // Missing / ill-typed fields fall back to schema defaults here; the defaults are valid,
        // so validate() only reports range violations of the values that were actually present.
        // This lets type, enum, unknown-key and range problems be reported in one exception.
        val defaults = AppSettings.Default
        val settings = AppSettings(
            backend = backend ?: defaults.backend,
            quantization = quantization ?: defaults.quantization,
            threads = threads ?: defaults.threads,
            sampleRate = sampleRate ?: defaults.sampleRate,
            speechRate = speechRate ?: defaults.speechRate,
            pitchSemitones = pitch ?: defaults.pitchSemitones,
            volumeNormalization = volumeNormalization ?: defaults.volumeNormalization,
            tone = tone ?: defaults.tone,
            temperature = temperature ?: defaults.temperature,
            topP = topP ?: defaults.topP,
            topK = topK ?: defaults.topK,
            repetitionPenalty = repetitionPenalty ?: defaults.repetitionPenalty,
            seed = seed ?: defaults.seed,
            chunkFrames = chunkFrames ?: defaults.chunkFrames,
            streaming = streaming ?: defaults.streaming,
            maxFrames = maxFrames ?: defaults.maxFrames,
        )
        errors += validate(settings)
        if (errors.isNotEmpty()) throw SettingsValidationException(formatErrors(errors))
        return StoredSettings(settings = settings, model = model)
    }

    // -----------------------------------------------------------------------------------------
    // Validation and clamping
    // -----------------------------------------------------------------------------------------

    /**
     * Returns every schema violation in [settings] as a user-presentable message; an empty list
     * means the settings are valid. Checks integer ranges, finite floats and the sample-rate set.
     */
    fun validate(settings: AppSettings): List<String> {
        val errors = ArrayList<String>()
        if (settings.threads !in MIN_THREADS..MAX_THREADS) errors += "threads=${settings.threads} 超出范围 $MIN_THREADS..$MAX_THREADS"
        if (settings.sampleRate !in SAMPLE_RATES) errors += "sampleRate=${settings.sampleRate} 不在允许值 $SAMPLE_RATES 中"
        checkFloat(errors, "speechRate", settings.speechRate, MIN_SPEECH_RATE, MAX_SPEECH_RATE)
        checkFloat(errors, "pitchSemitones", settings.pitchSemitones, MIN_PITCH_SEMITONES, MAX_PITCH_SEMITONES)
        checkFloat(errors, "temperature", settings.temperature, MIN_TEMPERATURE, MAX_TEMPERATURE)
        checkFloat(errors, "topP", settings.topP, MIN_TOP_P, MAX_TOP_P)
        if (settings.topK !in MIN_TOP_K..MAX_TOP_K) errors += "topK=${settings.topK} 超出范围 $MIN_TOP_K..$MAX_TOP_K"
        checkFloat(errors, "repetitionPenalty", settings.repetitionPenalty, MIN_REPETITION_PENALTY, MAX_REPETITION_PENALTY)
        if (settings.seed !in MIN_SEED..MAX_SEED) errors += "seed=${settings.seed} 超出范围 $MIN_SEED..$MAX_SEED"
        if (settings.chunkFrames !in MIN_CHUNK_FRAMES..MAX_CHUNK_FRAMES) errors += "chunkFrames=${settings.chunkFrames} 超出范围 $MIN_CHUNK_FRAMES..$MAX_CHUNK_FRAMES"
        if (settings.maxFrames !in MIN_MAX_FRAMES..MAX_MAX_FRAMES) errors += "maxFrames=${settings.maxFrames} 超出范围 $MIN_MAX_FRAMES..$MAX_MAX_FRAMES"
        return errors
    }

    /** True when [settings] passes [validate]. */
    fun isValid(settings: AppSettings): Boolean = validate(settings).isEmpty()

    /**
     * Explicit sanitizer for values that do not come from validated JSON (UI edits, defaults).
     * Continuous / integer fields are clamped into range; non-finite floats fall back to their
     * default; an unsupported `sampleRate` snaps to the nearest allowed rate (ties go lower);
     * enums are already type-safe. Idempotent: `clamp(clamp(x)) == clamp(x)`.
     */
    fun clamp(settings: AppSettings): AppSettings {
        val d = AppSettings.Default
        return settings.copy(
            threads = settings.threads.coerceIn(MIN_THREADS, MAX_THREADS),
            sampleRate = nearestSampleRate(settings.sampleRate),
            speechRate = finiteOr(settings.speechRate, d.speechRate).coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE),
            pitchSemitones = finiteOr(settings.pitchSemitones, d.pitchSemitones).coerceIn(MIN_PITCH_SEMITONES, MAX_PITCH_SEMITONES),
            temperature = finiteOr(settings.temperature, d.temperature).coerceIn(MIN_TEMPERATURE, MAX_TEMPERATURE),
            topP = finiteOr(settings.topP, d.topP).coerceIn(MIN_TOP_P, MAX_TOP_P),
            topK = settings.topK.coerceIn(MIN_TOP_K, MAX_TOP_K),
            repetitionPenalty = finiteOr(settings.repetitionPenalty, d.repetitionPenalty).coerceIn(MIN_REPETITION_PENALTY, MAX_REPETITION_PENALTY),
            seed = settings.seed.coerceIn(MIN_SEED, MAX_SEED),
            chunkFrames = settings.chunkFrames.coerceIn(MIN_CHUNK_FRAMES, MAX_CHUNK_FRAMES),
            maxFrames = settings.maxFrames.coerceIn(MIN_MAX_FRAMES, MAX_MAX_FRAMES),
        )
    }

    /** Nearest allowed sample rate; ties resolve to the lower rate. */
    fun nearestSampleRate(rate: Int): Int {
        var best = SAMPLE_RATES[0]
        var bestDistance = Long.MAX_VALUE
        for (candidate in SAMPLE_RATES) {
            val distance = kotlin.math.abs(candidate.toLong() - rate.toLong())
            if (distance < bestDistance) {
                best = candidate
                bestDistance = distance
            }
        }
        return best
    }

    /**
     * Default settings for a device with [cpuCores] logical cores: `threads = min(4, cores)`
     * clamped to 1..8 (schema default is 4). Other fields equal [AppSettings.Default].
     */
    fun defaultsForCores(cpuCores: Int): AppSettings =
        AppSettings.Default.copy(threads = cpuCores.coerceAtLeast(1).coerceAtMost(4).coerceIn(MIN_THREADS, MAX_THREADS))

    // -----------------------------------------------------------------------------------------
    // Wire mapping helpers
    // -----------------------------------------------------------------------------------------

    fun backendWire(value: InferenceBackendOption): String = when (value) {
        InferenceBackendOption.CPU -> "cpu"
        InferenceBackendOption.NNAPI -> "nnapi"
    }

    fun quantizationWire(value: QuantizationOption): String = when (value) {
        QuantizationOption.AUTO -> "auto"
        QuantizationOption.INT8 -> "int8"
        QuantizationOption.INT4 -> "int4"
    }

    fun modelWire(value: Audio8ModelId): String = value.shortName

    fun toneWire(value: TonePreset): String = value.id

    // -----------------------------------------------------------------------------------------
    // Internals
    // -----------------------------------------------------------------------------------------

    private fun formatErrors(errors: List<String>): String = "设置校验失败：" + errors.joinToString("；")

    private fun checkFloat(errors: MutableList<String>, name: String, value: Float, min: Float, max: Float) {
        if (!value.isFinite() || value < min || value > max) errors += "$name=$value 超出范围 $min..$max"
    }

    private fun finiteOr(value: Float, fallback: Float): Float = if (value.isFinite()) value else fallback

    private fun kindOf(element: JsonElement): String = when (element) {
        is JsonObject -> "对象"
        is JsonArray -> "数组"
        is JsonNull -> "null"
        is JsonPrimitive -> if (element.isString) "字符串" else "数字/布尔"
    }

    private fun JsonObject.primitiveField(key: String, errors: MutableList<String>): JsonPrimitive? {
        val el = this[key] ?: return null
        if (el !is JsonPrimitive || el is JsonNull) {
            errors += "字段 $key 类型错误：需要标量值，实际为 ${kindOf(el)}"
            return null
        }
        return el
    }

    private fun JsonObject.intField(key: String, errors: MutableList<String>): Int? {
        val el = primitiveField(key, errors) ?: return null
        if (el.isString) {
            errors += "字段 $key 必须是整数，实际为字符串 \"${el.content}\""
            return null
        }
        val v = integralNumberOrNull(el.content)
        if (v == null || v < Int.MIN_VALUE || v > Int.MAX_VALUE) {
            errors += "字段 $key 必须是整数，实际为 ${el.content}"
            return null
        }
        return v.toInt()
    }

    private fun JsonObject.longField(key: String, errors: MutableList<String>): Long? {
        val el = primitiveField(key, errors) ?: return null
        if (el.isString) {
            errors += "字段 $key 必须是整数，实际为字符串 \"${el.content}\""
            return null
        }
        val v = integralNumberOrNull(el.content)
        if (v == null) {
            errors += "字段 $key 必须是整数，实际为 ${el.content}"
            return null
        }
        return v
    }

    /** JSON number token: optional minus, integer part, optional fraction, optional exponent. */
    private val NUMBER_TOKEN = Regex("^(-?)(\\d+)(?:\\.(\\d+))?(?:[eE]([+-]?\\d+))?$")

    /**
     * Parses a JSON number token as a mathematical integer representable by [Long]. JSON has a
     * single number type, so whole-valued forms such as `4.0`, `4e0` or `40e-1` are accepted just
     * like `4`. Fractions such as `4.5`, non-number tokens (`true`) and values outside the Long
     * range return null. Never builds arbitrarily large intermediates for huge exponents.
     */
    private fun integralNumberOrNull(content: String): Long? {
        val match = NUMBER_TOKEN.matchEntire(content) ?: return null
        val negative = match.groupValues[1].isNotEmpty()
        val fraction = match.groupValues[3]
        val exponentText = match.groupValues[4]
        val digits = (match.groupValues[2] + fraction).trimStart('0')
        if (digits.isEmpty()) return 0L
        val exponent = if (exponentText.isEmpty()) 0 else exponentText.toIntOrNull() ?: return null
        // value = digits * 10^shift, with `digits` free of leading and (after the checks below)
        // trailing zeros, so at most 19 significant digits can fit into a Long.
        val shift = exponent.toLong() - fraction.length.toLong()
        var significant = digits
        if (shift < 0L) {
            val remove = -shift
            if (remove > significant.length.toLong()) return null
            val keep = significant.length - remove.toInt()
            for (i in keep until significant.length) if (significant[i] != '0') return null
            significant = significant.substring(0, keep)
        } else {
            if (shift > 19L || significant.length.toLong() + shift > 19L) return null
            significant += "0".repeat(shift.toInt())
        }
        // Significant digits above Long.MAX_VALUE do not fit (nor does the sign-extended
        // Long.MIN_VALUE pattern, which is outside every schema range anyway): report as non-integer.
        val magnitude = significant.toLongOrNull() ?: return null
        return if (negative) -magnitude else magnitude
    }

    private fun JsonObject.floatField(key: String, errors: MutableList<String>): Float? {
        val el = primitiveField(key, errors) ?: return null
        if (el.isString) {
            errors += "字段 $key 必须是数字，实际为字符串 \"${el.content}\""
            return null
        }
        val v = el.content.toFloatOrNull()
        if (v == null || !v.isFinite()) {
            errors += "字段 $key 必须是有限数字，实际为 ${el.content}"
            return null
        }
        return v
    }

    private fun JsonObject.boolField(key: String, errors: MutableList<String>): Boolean? {
        val el = primitiveField(key, errors) ?: return null
        if (el.isString) {
            errors += "字段 $key 必须是布尔值 true/false，实际为字符串 \"${el.content}\""
            return null
        }
        val v = el.booleanOrNull
        if (v == null) {
            errors += "字段 $key 必须是布尔值 true/false，实际为 ${el.content}"
            return null
        }
        return v
    }

    private fun JsonObject.stringField(key: String, errors: MutableList<String>): String? {
        val el = this[key] ?: return null
        if (el !is JsonPrimitive || el is JsonNull || !el.isString) {
            errors += "字段 $key 必须是字符串，实际为 ${kindOf(el)}"
            return null
        }
        return el.content
    }
}
