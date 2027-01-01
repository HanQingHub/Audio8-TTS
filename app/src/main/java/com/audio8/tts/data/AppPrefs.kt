package com.audio8.tts.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Small persistent key/value store backed by SharedPreferences. All writes are committed
 * asynchronously (apply) except where [commit] is requested. Values are plain primitives so the
 * controller owns all JSON encoding / validation of richer settings.
 */
class AppPrefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("audio8_prefs", Context.MODE_PRIVATE)

    fun getString(key: String, default: String? = null): String? = sp.getString(key, default)
    fun putString(key: String, value: String?) {
        sp.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }

    fun getBool(key: String, default: Boolean = false): Boolean = sp.getBoolean(key, default)
    fun putBool(key: String, value: Boolean) {
        sp.edit().putBoolean(key, value).apply()
    }

    fun getInt(key: String, default: Int = 0): Int = sp.getInt(key, default)
    fun putInt(key: String, value: Int) {
        sp.edit().putInt(key, value).apply()
    }

    fun getLong(key: String, default: Long = 0L): Long = sp.getLong(key, default)
    fun putLong(key: String, value: Long) {
        sp.edit().putLong(key, value).apply()
    }

    fun remove(key: String) {
        sp.edit().remove(key).apply()
    }

    companion object {
        const val KEY_PRIVACY_ACCEPTED = "privacy_accepted"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_WIFI_ONLY = "wifi_only"
        const val KEY_ADVANCED_UNLOCKED = "advanced_unlocked"
        const val KEY_SETTINGS_JSON = "advanced_settings_json"
        const val KEY_SOURCE_ORDER = "download_source_order"
        const val KEY_BENCHMARK_SCORE = "cpu_benchmark_score"
        const val KEY_BENCHMARK_AT = "cpu_benchmark_at_ms"
        const val KEY_CURRENT_MODEL = "current_model"
        const val KEY_UPDATE_POLICY = "update_policy"

        /** Last known "model package complete on disk" flags, used to render the first frame without file stats. */
        const val KEY_LIGHT_INSTALLED = "model_light_installed"
        const val KEY_QUALITY_INSTALLED = "model_quality_installed"
    }
}
