package com.audio8.tts.settings

import com.audio8.tts.audio.TonePreset
import com.audio8.tts.ui.AppSettings
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.InferenceBackendOption
import com.audio8.tts.ui.QuantizationOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class AppSettingsCodecTest {

    private fun valid(): AppSettings = AppSettings.Default

    private fun mutateJson(base: AppSettings = valid(), block: (MutableMap<String, String>) -> Unit): String {
        val map = LinkedHashMap<String, String>()
        for ((k, v) in Json.parseToJsonElement(AppSettingsCodec.encode(base)).jsonObject) {
            map[k] = v.toString()
        }
        block(map)
        return map.entries.joinToString(",", "{", "}") { (k, v) -> "\"$k\":$v" }
    }

    private fun failureMessage(json: String): String {
        val result = AppSettingsCodec.decode(json)
        assertTrue("expected failure for: $json", result.isFailure)
        val e = result.exceptionOrNull()
        assertTrue(e is SettingsValidationException)
        return e!!.message!!
    }

    // ---- roundtrip --------------------------------------------------------------------------

    @Test
    fun defaultsRoundTrip() {
        val encoded = AppSettingsCodec.encode(valid())
        val decoded = AppSettingsCodec.decode(encoded)
        assertTrue(decoded.isSuccess)
        assertEquals(valid(), decoded.getOrThrow().settings)
        assertNull(decoded.getOrThrow().model)
    }

    @Test
    fun encodeCarriesSchemaVersionAndAllKeys() {
        val obj = Json.parseToJsonElement(AppSettingsCodec.encode(valid())).jsonObject
        assertEquals(2, (obj["schemaVersion"] as JsonPrimitive).content.toInt())
        assertEquals(AppSettingsCodec.ALL_KEYS.filter { it != "model" }.toSet(), obj.keys)
        assertFalse("model omitted when null", obj.containsKey("model"))
        assertEquals(JsonPrimitive("cpu"), obj["backend"])
        assertEquals(JsonPrimitive("auto"), obj["quantization"])
        assertEquals(JsonPrimitive("natural"), obj["tone"])
    }

    @Test
    fun nonDefaultValuesRoundTripWithModel() {
        val custom = AppSettings(
            backend = InferenceBackendOption.NNAPI,
            quantization = QuantizationOption.INT4,
            threads = 6,
            sampleRate = 48000,
            speechRate = 1.35f,
            pitchSemitones = -3f,
            volumeNormalization = false,
            tone = TonePreset.DEEP,
            temperature = 0.25f,
            topP = 0.5f,
            topK = 120,
            repetitionPenalty = 1.25f,
            seed = 2_147_483_647L,
            chunkFrames = 96,
            streaming = true,
            maxFrames = 1024,
        )
        val encoded = AppSettingsCodec.encode(custom, Audio8ModelId.PREVIEW_0_6B)
        val decoded = AppSettingsCodec.decodeOrThrow(encoded)
        assertEquals(custom, decoded.settings)
        assertEquals(Audio8ModelId.PREVIEW_0_6B, decoded.model)
        val obj = Json.parseToJsonElement(encoded).jsonObject
        assertEquals(JsonPrimitive("0.6B"), obj["model"])
        assertEquals(JsonPrimitive("nnapi"), obj["backend"])
        assertEquals(JsonPrimitive("int4"), obj["quantization"])
        assertEquals(JsonPrimitive("deep"), obj["tone"])
        // speechRate is a JSON number on the wire (not a quoted string).
        assertEquals(JsonPrimitive(1.35f), obj["speechRate"])
        // Encoded with the custom seed above (2_147_483_647), not the schema default 42.
        assertEquals(JsonPrimitive(2_147_483_647L), obj["seed"])
    }

    @Test
    fun everyToneRoundTrips() {
        for (tone in TonePreset.entries) {
            val s = valid().copy(tone = tone)
            val encoded = AppSettingsCodec.encode(s)
            assertTrue(encoded.contains("\"tone\":\"${tone.id}\""))
            assertEquals(s, AppSettingsCodec.decodeOrThrow(encoded).settings)
        }
    }

    @Test
    fun legacyV1DocumentWithoutToneDecodesToNatural() {
        val legacy = mutateJson { it["schemaVersion"] = "1"; it.remove("tone") }
        val decoded = AppSettingsCodec.decodeOrThrow(legacy)
        assertEquals(TonePreset.NATURAL, decoded.settings.tone)
        assertEquals(valid(), decoded.settings)
    }

    @Test
    fun legacyV1DocumentWithToneValidatesIt() {
        val ok = mutateJson { it["schemaVersion"] = "1"; it["tone"] = "\"bright\"" }
        assertEquals(TonePreset.BRIGHT, AppSettingsCodec.decodeOrThrow(ok).settings.tone)
        val bad = mutateJson { it["schemaVersion"] = "1"; it["tone"] = "\"shout\"" }
        assertTrue(failureMessage(bad).contains("tone"))
    }

    @Test
    fun everySampleRateRoundTrips() {
        for (rate in AppSettingsCodec.SAMPLE_RATES) {
            val s = valid().copy(sampleRate = rate)
            assertEquals(s, AppSettingsCodec.decodeOrThrow(AppSettingsCodec.encode(s)).settings)
        }
    }

    @Test
    fun everyEnumRoundTrips() {
        for (backend in InferenceBackendOption.entries) {
            for (q in QuantizationOption.entries) {
                for (m in Audio8ModelId.entries) {
                    val s = valid().copy(backend = backend, quantization = q)
                    val d = AppSettingsCodec.decodeOrThrow(AppSettingsCodec.encode(s, m))
                    assertEquals(s, d.settings)
                    assertEquals(m, d.model)
                }
            }
        }
    }

    @Test
    fun modelAutoAndNullMeanFollowRecommendation() {
        val withAuto = mutateJson { it["model"] = "\"auto\"" }
        assertNull(AppSettingsCodec.decodeOrThrow(withAuto).model)
        val withNull = mutateJson { it["model"] = "null" }
        assertNull(AppSettingsCodec.decodeOrThrow(withNull).model)
        val with01 = mutateJson { it["model"] = "\"0.1B\"" }
        assertEquals(Audio8ModelId.PREVIEW_0_1B, AppSettingsCodec.decodeOrThrow(with01).model)
    }

    // ---- malformed / strict type rejection ----------------------------------------------------

    @Test
    fun invalidJsonIsRejectedWithResultFailure() {
        for (bad in listOf("", "   ", "{", "not json", "[]", "\"str\"", "42", "null", "{\"a\":1,}", "{'a':1}")) {
            val r = AppSettingsCodec.decode(bad)
            assertTrue("expected failure for <$bad>", r.isFailure)
            assertTrue(r.exceptionOrNull() is SettingsValidationException)
        }
    }

    @Test
    fun topLevelMustBeObject() {
        assertTrue(failureMessage("[1,2,3]").contains("顶层必须是对象"))
    }

    @Test
    fun unknownFieldsAreRejectedNotIgnored() {
        val msg = failureMessage(mutateJson { it["bogus"] = "1"; it["another"] = "\"x\"" })
        assertTrue(msg.contains("未知字段"))
        assertTrue(msg.contains("bogus"))
        assertTrue(msg.contains("another"))
    }

    @Test
    fun missingRequiredFieldsAreRejected() {
        for (key in AppSettingsCodec.ALL_KEYS.filter { it != "model" }) {
            val msg = failureMessage(mutateJson { it.remove(key) })
            assertTrue("removing $key -> $msg", msg.contains("缺少必填字段") && msg.contains(key))
        }
    }

    @Test
    fun schemaVersionMustBeTwoOrLegacyOne() {
        assertTrue(failureMessage(mutateJson { it["schemaVersion"] = "3" }).contains("schemaVersion"))
        assertTrue(failureMessage(mutateJson { it["schemaVersion"] = "0" }).contains("schemaVersion"))
        assertTrue(failureMessage(mutateJson { it["schemaVersion"] = "\"2\"" }).contains("schemaVersion"))
        assertTrue(failureMessage(mutateJson { it["schemaVersion"] = "2.5" }).contains("schemaVersion"))
        // Legacy 1 is accepted only when every legacy field is present.
        assertEquals(valid(), AppSettingsCodec.decodeOrThrow(mutateJson { it["schemaVersion"] = "1" }).settings)
    }

    @Test
    fun integerFieldsRejectWrongTypesAndFractions() {
        val intKeys = listOf("threads", "sampleRate", "topK", "seed", "chunkFrames", "maxFrames")
        for (key in intKeys) {
            for (bad in listOf("\"4\"", "4.5", "true", "null", "[4]", "{}")) {
                val msg = failureMessage(mutateJson { it[key] = bad })
                assertTrue("$key=$bad -> $msg", msg.contains(key))
            }
        }
    }

    @Test
    fun floatFieldsRejectStringsAndBooleans() {
        val floatKeys = listOf("speechRate", "pitchSemitones", "temperature", "topP", "repetitionPenalty")
        for (key in floatKeys) {
            for (bad in listOf("\"1.0\"", "true", "null", "\"NaN\"")) {
                val msg = failureMessage(mutateJson { it[key] = bad })
                assertTrue("$key=$bad -> $msg", msg.contains(key))
            }
        }
    }

    @Test
    fun integerFieldsAcceptIntegralFloatsButFloatFieldsAcceptInts() {
        // JSON has one number type: 4 and 4.0 are both valid integers for an integer field.
        assertEquals(4, AppSettingsCodec.decodeOrThrow(mutateJson { it["threads"] = "4.0" }).settings.threads)
        assertEquals(1.0f, AppSettingsCodec.decodeOrThrow(mutateJson { it["speechRate"] = "1" }).settings.speechRate)
    }

    @Test
    fun booleanFieldsAreStrict() {
        for (key in listOf("streaming", "volumeNormalization")) {
            for (bad in listOf("\"true\"", "1", "0", "null")) {
                val msg = failureMessage(mutateJson { it[key] = bad })
                assertTrue("$key=$bad -> $msg", msg.contains(key))
            }
        }
    }

    @Test
    fun enumFieldsAreStrict() {
        assertTrue(failureMessage(mutateJson { it["backend"] = "\"CPU\"" }).contains("backend"))
        assertTrue(failureMessage(mutateJson { it["backend"] = "\"gpu\"" }).contains("backend"))
        assertTrue(failureMessage(mutateJson { it["backend"] = "1" }).contains("backend"))
        assertTrue(failureMessage(mutateJson { it["quantization"] = "\"INT8\"" }).contains("quantization"))
        assertTrue(failureMessage(mutateJson { it["quantization"] = "\"fp16\"" }).contains("quantization"))
        assertTrue(failureMessage(mutateJson { it["model"] = "\"0.3B\"" }).contains("model"))
        assertTrue(failureMessage(mutateJson { it["model"] = "0.6" }).contains("model"))
        assertTrue(failureMessage(mutateJson { it["tone"] = "\"WARM\"" }).contains("tone"))
        assertTrue(failureMessage(mutateJson { it["tone"] = "\"shout\"" }).contains("tone"))
        assertTrue(failureMessage(mutateJson { it["tone"] = "1" }).contains("tone"))
        assertTrue(failureMessage(mutateJson { it["tone"] = "null" }).contains("tone"))
    }

    // ---- range rejection ----------------------------------------------------------------------

    @Test
    fun outOfRangeIntegersAreRejectedNotClamped() {
        val cases = mapOf(
            "threads" to listOf("0", "9", "-1", "100"),
            "sampleRate" to listOf("0", "8000", "22050", "44101", "-44100"),
            "topK" to listOf("0", "201", "-5"),
            "seed" to listOf("-1", "4294967296", "9999999999999999999999"),
            "chunkFrames" to listOf("3", "129", "0"),
            "maxFrames" to listOf("31", "1025", "0"),
        )
        for ((key, values) in cases) {
            for (v in values) {
                val msg = failureMessage(mutateJson { it[key] = v })
                assertTrue("$key=$v -> $msg", msg.contains(key))
            }
        }
    }

    @Test
    fun outOfRangeFloatsAreRejectedNotClamped() {
        val cases = mapOf(
            "speechRate" to listOf("0.49", "2.01", "-1", "0"),
            "pitchSemitones" to listOf("-12.01", "12.01", "13"),
            "temperature" to listOf("0.09", "2.01", "0"),
            "topP" to listOf("0.04", "1.01", "-0.5"),
            "repetitionPenalty" to listOf("0.79", "2.01", "0"),
        )
        for ((key, values) in cases) {
            for (v in values) {
                val msg = failureMessage(mutateJson { it[key] = v })
                assertTrue("$key=$v -> $msg", msg.contains(key))
            }
        }
    }

    @Test
    fun boundaryValuesAreAccepted() {
        val cases = listOf(
            mapOf("threads" to "1", "topK" to "1", "seed" to "0", "chunkFrames" to "4", "maxFrames" to "32"),
            mapOf("threads" to "8", "topK" to "200", "seed" to "4294967295", "chunkFrames" to "128", "maxFrames" to "1024"),
        )
        for (c in cases) {
            val s = AppSettingsCodec.decodeOrThrow(mutateJson { c.forEach { (k, v) -> it[k] = v } }).settings
            assertEquals(c["threads"]!!.toInt(), s.threads)
            assertEquals(c["topK"]!!.toInt(), s.topK)
            assertEquals(c["seed"]!!.toLong(), s.seed)
            assertEquals(c["chunkFrames"]!!.toInt(), s.chunkFrames)
            assertEquals(c["maxFrames"]!!.toInt(), s.maxFrames)
        }
        val low = mapOf("speechRate" to "0.5", "pitchSemitones" to "-12", "temperature" to "0.10", "topP" to "0.05", "repetitionPenalty" to "0.80")
        val high = mapOf("speechRate" to "2.0", "pitchSemitones" to "12", "temperature" to "2.00", "topP" to "1.0", "repetitionPenalty" to "2.0")
        for (c in listOf(low, high)) {
            val s = AppSettingsCodec.decodeOrThrow(mutateJson { c.forEach { (k, v) -> it[k] = v } }).settings
            assertTrue(AppSettingsCodec.isValid(s))
        }
    }

    @Test
    fun multipleErrorsAreReportedTogether() {
        val msg = failureMessage(mutateJson { it["threads"] = "0"; it["topK"] = "999"; it["backend"] = "\"x\""; it["oops"] = "1" })
        assertTrue(msg.contains("threads") && msg.contains("topK") && msg.contains("backend") && msg.contains("oops"))
    }

    @Test
    fun deeplyNestedGarbageDoesNotCrash() {
        val r = AppSettingsCodec.decode("{\"schemaVersion\":1,\"threads\":" + "[".repeat(200) + "]".repeat(200) + "}")
        assertTrue(r.isFailure)
    }

    // ---- validate / clamp ----------------------------------------------------------------------

    @Test
    fun validateReportsEachViolation() {
        val bad = valid().copy(threads = 0, topK = 0, sampleRate = 12345, temperature = Float.NaN, maxFrames = 5000)
        val errors = AppSettingsCodec.validate(bad)
        assertTrue(errors.any { it.contains("threads") })
        assertTrue(errors.any { it.contains("topK") })
        assertTrue(errors.any { it.contains("sampleRate") })
        assertTrue(errors.any { it.contains("temperature") })
        assertTrue(errors.any { it.contains("maxFrames") })
        assertFalse(AppSettingsCodec.isValid(bad))
        assertTrue(AppSettingsCodec.isValid(valid()))
    }

    @Test
    fun clampPullsIntoRangeAndIsIdempotent() {
        val wild = AppSettings(
            backend = InferenceBackendOption.NNAPI,
            quantization = QuantizationOption.INT4,
            threads = 99,
            sampleRate = 30000,
            speechRate = 9f,
            pitchSemitones = -40f,
            volumeNormalization = false,
            temperature = Float.POSITIVE_INFINITY,
            topP = -1f,
            topK = 0,
            repetitionPenalty = 5f,
            seed = -5L,
            chunkFrames = 500,
            streaming = true,
            maxFrames = 1,
        )
        val c = AppSettingsCodec.clamp(wild)
        assertEquals(8, c.threads)
        assertEquals(24000, c.sampleRate) // 30000 is closer to 24000 (6000) than 44100 (14100)
        assertEquals(2.0f, c.speechRate)
        assertEquals(-12f, c.pitchSemitones)
        assertEquals(AppSettings.Default.temperature, c.temperature) // non-finite -> default
        assertEquals(0.05f, c.topP)
        assertEquals(1, c.topK)
        assertEquals(2.0f, c.repetitionPenalty)
        assertEquals(0L, c.seed)
        assertEquals(128, c.chunkFrames)
        assertEquals(32, c.maxFrames)
        // Type-safe enums / booleans untouched.
        assertEquals(InferenceBackendOption.NNAPI, c.backend)
        assertEquals(QuantizationOption.INT4, c.quantization)
        assertFalse(c.volumeNormalization)
        assertTrue(c.streaming)
        assertTrue(AppSettingsCodec.isValid(c))
        assertEquals(c, AppSettingsCodec.clamp(c))
        // Clamped settings round-trip through the strict codec.
        assertEquals(c, AppSettingsCodec.decodeOrThrow(AppSettingsCodec.encode(c)).settings)
    }

    @Test
    fun clampHandlesNegativeAndHugeIntegersWithoutOverflow() {
        val c = AppSettingsCodec.clamp(valid().copy(threads = Int.MIN_VALUE, topK = Int.MAX_VALUE, seed = Long.MIN_VALUE, chunkFrames = Int.MAX_VALUE, maxFrames = Int.MIN_VALUE, sampleRate = Int.MIN_VALUE))
        assertEquals(1, c.threads)
        assertEquals(200, c.topK)
        assertEquals(0L, c.seed)
        assertEquals(128, c.chunkFrames)
        assertEquals(32, c.maxFrames)
        assertEquals(16000, c.sampleRate)
        assertEquals(8, AppSettingsCodec.clamp(valid().copy(threads = Int.MAX_VALUE)).threads)
    }

    @Test
    fun nearestSampleRateTiesGoLower() {
        assertEquals(16000, AppSettingsCodec.nearestSampleRate(100))
        assertEquals(44100, AppSettingsCodec.nearestSampleRate(44100))
        assertEquals(16000, AppSettingsCodec.nearestSampleRate(20000)) // exactly between 16000 and 24000
        assertEquals(44100, AppSettingsCodec.nearestSampleRate(40000))
        assertEquals(48000, AppSettingsCodec.nearestSampleRate(100000))
    }

    @Test
    fun clampLeavesValidSettingsUnchanged() {
        val s = valid()
        assertEquals(s, AppSettingsCodec.clamp(s))
        assertEquals(s, AppSettingsCodec.clamp(AppSettingsCodec.clamp(s)))
    }

    @Test
    fun defaultsForCoresUsesMinOfFourAndCores() {
        assertEquals(1, AppSettingsCodec.defaultsForCores(1).threads)
        assertEquals(3, AppSettingsCodec.defaultsForCores(3).threads)
        assertEquals(4, AppSettingsCodec.defaultsForCores(4).threads)
        assertEquals(4, AppSettingsCodec.defaultsForCores(8).threads)
        assertEquals(1, AppSettingsCodec.defaultsForCores(0).threads)
        assertEquals(1, AppSettingsCodec.defaultsForCores(-3).threads)
        assertEquals(AppSettings.Default.copy(threads = 2), AppSettingsCodec.defaultsForCores(2))
        assertEquals(4, AppSettings.Default.threads)
    }

    @Test
    fun schemaDefaultsMatchContract() {
        val d = AppSettings.Default
        assertEquals(InferenceBackendOption.CPU, d.backend)
        assertEquals(QuantizationOption.AUTO, d.quantization)
        assertEquals(4, d.threads)
        assertEquals(44100, d.sampleRate)
        assertEquals(1.0f, d.speechRate)
        assertEquals(0f, d.pitchSemitones)
        assertTrue(d.volumeNormalization)
        assertEquals(TonePreset.NATURAL, d.tone)
        assertEquals(0.7f, d.temperature)
        assertEquals(0.9f, d.topP)
        assertEquals(50, d.topK)
        assertEquals(1.0f, d.repetitionPenalty)
        assertEquals(42L, d.seed)
        assertEquals(24, d.chunkFrames)
        assertFalse(d.streaming)
        assertEquals(256, d.maxFrames)
        assertNotNull(AppSettingsCodec.encode(d))
    }

    @Test
    fun encodedJsonIsCanonicalAndStable() {
        val a = AppSettingsCodec.encode(valid(), Audio8ModelId.PREVIEW_0_1B)
        val b = AppSettingsCodec.encode(valid(), Audio8ModelId.PREVIEW_0_1B)
        assertEquals(a, b)
        assertFalse(a.contains("\n"))
        val obj: JsonObject = Json.parseToJsonElement(a).jsonObject
        assertEquals(AppSettingsCodec.ALL_KEYS.toSet(), obj.keys)
    }
}
