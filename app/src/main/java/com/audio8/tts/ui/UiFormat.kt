package com.audio8.tts.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shared deterministic formatting helpers (kept in com.audio8.tts.ui per contract). */
object UiFormat {
    fun bytes(value: Long): String {
        if (value <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = value.toDouble()
        var i = 0
        while (v >= 1024.0 && i < units.lastIndex) {
            v /= 1024.0
            i++
        }
        return if (i == 0) "${value} B" else String.format(Locale.US, "%.2f %s", v, units[i])
    }

    fun speed(bytesPerSec: Double): String = if (bytesPerSec <= 0.0) "—" else "${bytes(bytesPerSec.toLong())}/s"

    fun eta(seconds: Long?): String {
        if (seconds == null || seconds < 0) return "—"
        return when {
            seconds < 60 -> "${seconds} 秒"
            seconds < 3600 -> "${seconds / 60} 分 ${seconds % 60} 秒"
            else -> "${seconds / 3600} 小时 ${(seconds % 3600) / 60} 分"
        }
    }

    fun clock(ms: Long): String {
        val total = ms.coerceAtLeast(0L) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun durationSec(ms: Long, digits: Int = 1): String =
        String.format(Locale.US, "%.${digits}f s", ms.coerceAtLeast(0L) / 1000.0)

    fun seconds(ms: Long): String = durationSec(ms, 1)

    fun millis(ms: Long): String =
        if (ms <= 0L) "—" else if (ms >= 1000) String.format(Locale.US, "%.2f s", ms / 1000.0) else "${ms} ms"

    fun rtf(v: Double): String = if (v <= 0.0) "—" else String.format(Locale.US, "%.2f×", v)

    fun decimal(v: Double, digits: Int = 2): String = String.format(Locale.US, "%.${digits}f", v)

    fun percent(fraction: Float): String = "${(fraction.coerceIn(0f, 1f) * 100).roundToIntCompat()}%"

    private val timeFmt = ThreadLocal.withInitial { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    private val monthDayTimeFmt = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    private val fullFmt = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }

    fun time(epochMs: Long): String = if (epochMs <= 0L) "—" else timeFmt.get()!!.format(Date(epochMs))
    fun shortDate(epochMs: Long): String = if (epochMs <= 0L) "—" else monthDayTimeFmt.get()!!.format(Date(epochMs))
    fun dateTime(epochMs: Long): String = shortDate(epochMs)
    fun fullDateTime(epochMs: Long): String = if (epochMs <= 0L) "—" else fullFmt.get()!!.format(Date(epochMs))

    fun fileName(path: String?): String {
        if (path.isNullOrBlank()) return ""
        return path.substringAfterLast('/').substringAfterLast('\\')
    }

    private fun Float.roundToIntCompat(): Int = kotlin.math.round(this).toInt()
}
