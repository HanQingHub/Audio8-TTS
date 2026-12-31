package com.audio8.tts

import android.app.Application
import android.util.Log
import com.audio8.tts.controller.AndroidNetworkPolicy
import com.audio8.tts.controller.Audio8Controller
import com.audio8.tts.data.AppPrefs
import com.audio8.tts.download.ModelCatalog
import java.io.File

/**
 * Process-wide owner of the UI controller. The controller owns all inference sessions, audio
 * players, download workers and stores; [com.audio8.tts.MainActivity] only forwards user input.
 */
class Audio8Application : Application() {
    lateinit var controller: Audio8Controller
        private set

    /** Process start timestamp (uptime clock) used as the origin of the cold-start metric. */
    private var processAttachUptimeMs: Long = android.os.SystemClock.uptimeMillis()

    override fun attachBaseContext(base: android.content.Context) {
        processAttachUptimeMs = android.os.SystemClock.uptimeMillis()
        super.attachBaseContext(base)
    }

    override fun onCreate() {
        super.onCreate()
        val startedAt = System.nanoTime()
        val catalog = try {
            ModelCatalog.fromResource("/model_catalog.json")
        } catch (e: Exception) {
            Log.e(TAG, "无法读取模型目录", e)
            throw IllegalStateException("内置模型目录损坏，无法启动 Audio8：${e.message}", e)
        }
        val prefs = AppPrefs(this)
        controller = Audio8Controller(
            context = this,
            catalog = catalog,
            prefs = prefs,
            networkPolicy = AndroidNetworkPolicy(this),
            baseDir = File(filesDir, "audio8"),
            now = { System.currentTimeMillis() },
        )
        controller.processStartUptimeMs = processAttachUptimeMs
        controller.start()
        Log.i(TAG, "Audio8Application ready in ${(System.nanoTime() - startedAt) / 1_000_000} ms")
    }

    companion object {
        private const val TAG = "Audio8App"
    }
}
