package com.audio8.tts.update

/**
 * Auto-update core (ported from the PaperLens desktop updater): version comparison, GitHub
 * release manifest parsing, resumable APK download with SHA-256 verification and the pending
 * update metadata persisted across launches. Pure Kotlin/JVM — no Android dependencies — so the
 * whole flow is covered by JVM unit tests.
 */

/** Device-level update policy (same three-way choice as PaperLens: ask / auto / off). */
enum class UpdatePolicy(val label: String) {
    ASK("询问"),
    AUTO("自动"),
    OFF("关闭");

    companion object {
        fun parse(raw: String?): UpdatePolicy =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: ASK
    }
}

/** A published release that can update this app. [apkUrl] points at the APK asset. */
data class UpdateRelease(
    val version: String,
    val notes: String? = null,
    val publishedAt: String? = null,
    val apkName: String,
    val apkUrl: String,
    val sizeBytes: Long? = null,
    val sha256: String? = null,
)

sealed class UpdateCheckResult {
    data class Available(val release: UpdateRelease) : UpdateCheckResult()
    object UpToDate : UpdateCheckResult()
}

/** User-readable failure of a check, download or verification step. */
class UpdateException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Raised when a download is cancelled by the user; partial bytes are kept for an explicit retry. */
class UpdateCancelledException : Exception("已取消下载")

/** Semantic-version helpers for release tags such as "v1.2.0" or "1.2.0-beta.1". */
object UpdateVersion {
    private val TAG = Regex("^[vV]?(\\d+(?:\\.\\d+)*)(?:-([0-9A-Za-z.-]+))?(?:\\+([0-9A-Za-z.-]+))?$")

    /** Canonical version without a leading "v"; null when [tag] is not a version tag. */
    fun normalizeTag(tag: String?): String? {
        val raw = tag?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val m = TAG.matchEntire(raw) ?: return null
        val core = m.groupValues[1]
        val pre = m.groupValues[2]
        val build = m.groupValues[3]
        if (pre.isNotEmpty() && pre.split('.').any { it.isEmpty() }) return null
        if (build.isNotEmpty() && build.split('.').any { it.isEmpty() }) return null
        return buildString {
            append(core)
            if (pre.isNotEmpty()) append('-').append(pre)
            if (build.isNotEmpty()) append('+').append(build)
        }
    }

    /**
     * SemVer-style comparison (build metadata ignored, missing numeric parts count as zero,
     * a pre-release sorts below its release). An unparseable version sorts below any valid one.
     */
    fun compare(a: String, b: String): Int {
        val pa = parse(a)
        val pb = parse(b)
        if (!pa.valid || !pb.valid) {
            if (pa.valid == pb.valid) return 0
            return if (pa.valid) 1 else -1
        }
        val length = maxOf(pa.core.size, pb.core.size)
        for (i in 0 until length) {
            val x = pa.core.getOrElse(i) { 0L }
            val y = pb.core.getOrElse(i) { 0L }
            if (x != y) return x.compareTo(y)
        }
        val preA = pa.pre
        val preB = pb.pre
        if (preA == null && preB == null) return 0
        // A release has higher precedence than any pre-release of the same core version.
        if (preA == null) return 1
        if (preB == null) return -1
        val shared = minOf(preA.size, preB.size)
        for (i in 0 until shared) {
            val c = compareIdentifier(preA[i], preB[i])
            if (c != 0) return c
        }
        return preA.size.compareTo(preB.size)
    }

    fun isNewer(remote: String, current: String): Boolean = compare(remote, current) > 0

    private data class Parsed(val core: List<Long>, val pre: List<String>?, val valid: Boolean)

    private fun parse(version: String): Parsed {
        val raw = version.trim().removePrefix("v").removePrefix("V")
        val withoutBuild = raw.substringBefore('+')
        val corePart = withoutBuild.substringBefore('-')
        val prePart = withoutBuild.substringAfter('-', missingDelimiterValue = "")
        val parts = corePart.split('.')
        if (parts.isEmpty() || parts.any { it.isEmpty() || !it.all(Char::isDigit) }) {
            return Parsed(emptyList(), null, false)
        }
        val numbers = parts.map { it.toLongOrNull() ?: Long.MAX_VALUE }
        val pre = prePart.takeIf { it.isNotEmpty() }?.split('.')
        return Parsed(numbers, pre, true)
    }

    private fun compareIdentifier(a: String, b: String): Int {
        val na = a.toLongOrNull()
        val nb = b.toLongOrNull()
        if (na != null && nb != null) return na.compareTo(nb)
        // Numeric identifiers always have lower precedence than alphanumeric ones.
        if (na != null) return -1
        if (nb != null) return 1
        return a.compareTo(b)
    }
}

/** Lightweight outcome of a launch-time self check against a cached update package. */
sealed class UpdateStartupCheck {
    object NothingPending : UpdateStartupCheck()

    /** The cached package is intact and still newer than the running build. */
    data class PendingReady(val release: UpdateRelease) : UpdateStartupCheck()

    /** The cached package no longer matches the running build (already installed) or is corrupt. */
    data class Cleared(val reason: ClearReason) : UpdateStartupCheck()

    enum class ClearReason { ALREADY_INSTALLED, CORRUPT }
}

/**
 * Launch-time self check (the Android counterpart of PaperLens' startup self-check): reconcile a
 * pending update persisted by the previous session with the build that is actually running now.
 */
object UpdateStartup {
    fun evaluate(
        currentVersion: String,
        pending: PendingUpdate?,
        isIntact: (PendingUpdate) -> Boolean,
    ): UpdateStartupCheck {
        if (pending == null) return UpdateStartupCheck.NothingPending
        if (UpdateVersion.compare(currentVersion, pending.version) >= 0) {
            return UpdateStartupCheck.Cleared(UpdateStartupCheck.ClearReason.ALREADY_INSTALLED)
        }
        return if (isIntact(pending)) {
            UpdateStartupCheck.PendingReady(pending.toRelease())
        } else {
            UpdateStartupCheck.Cleared(UpdateStartupCheck.ClearReason.CORRUPT)
        }
    }
}
