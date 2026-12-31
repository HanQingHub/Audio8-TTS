package com.audio8.tts.platform

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Build
import android.os.StatFs
import com.audio8.tts.hardware.HardwareDetector
import com.audio8.tts.hardware.HardwareSnapshot
import java.io.File
import java.util.Locale

/**
 * Real, permission-free hardware detection for Audio8.
 *
 * Every value in the returned [HardwareSnapshot] comes from an Android API or a readable system
 * node at the moment [detect] runs. Unreadable or unsupported probes leave the corresponding
 * field empty / null and add a note to [HardwareSnapshot.notes]; nothing is invented or defaulted.
 * Individual probes are isolated: a failure in one (for example EGL on a headless device) never
 * prevents the others from reporting.
 *
 * [detect] performs disk and sysfs reads and creates a tiny offscreen EGL pbuffer; call it off
 * the main thread. It requests no permissions and does not load any model.
 *
 * @param context any context; the application context is retained.
 * @param cpuInfoFile `/proc/cpuinfo`; injectable for tests.
 * @param cpuFreqRoot `/sys/devices/system/cpu`; injectable for tests.
 * @param gpuProbe GPU string probe; defaults to [EglGpuProbe] (offscreen EGL + GLES20).
 */
class AndroidHardwareDetector(
    context: Context,
    private val cpuInfoFile: File = File("/proc/cpuinfo"),
    private val cpuFreqRoot: File = File("/sys/devices/system/cpu"),
    private val gpuProbe: GpuProbe = EglGpuProbe(),
) : HardwareDetector {

    private val appContext: Context = context.applicationContext ?: context

    override fun detect(): HardwareSnapshot {
        val notes = ArrayList<String>()

        val abis = Build.SUPPORTED_ABIS?.filter { it.isNotBlank() }?.distinct() ?: emptyList()
        val is64Bit = Build.SUPPORTED_64_BIT_ABIS?.any { it.isNotBlank() } == true ||
            abis.any { it.contains("64") }
        val sdk = Build.VERSION.SDK_INT

        val memory = readMemory(notes)
        val cpuCores = runCatching { Runtime.getRuntime().availableProcessors() }
            .getOrElse {
                notes.add("CPU 核心数读取失败：${it.javaClass.simpleName}: ${it.message}")
                0
            }
        val freqs = readCpuMaxFrequencies(notes)
        val cpuModel = readCpuModel(notes)
        val gpu = readGpu(notes)
        val nnapi = readNnapi(sdk, notes)
        val storage = readStorage(notes)

        return HardwareSnapshot(
            abis = abis,
            androidSdk = sdk,
            totalRamBytes = memory.first,
            availableRamBytes = memory.second,
            cpuCores = cpuCores,
            cpuMaxFreqKHz = freqs,
            cpuModel = cpuModel,
            gpuVendor = gpu.first,
            gpuRenderer = gpu.second,
            nnapiSupported = nnapi.first,
            availableStorageBytes = storage.first,
            is64Bit = is64Bit,
            benchmarkScore = null,
            totalStorageBytes = storage.second,
            glEsVersion = readGlEsVersion(notes),
            gpuNote = gpu.third,
            nnapiNote = nnapi.second,
            notes = notes.toList(),
        )
    }

    // ---------------------------------------------------------------------------------------
    // RAM
    // ---------------------------------------------------------------------------------------

    private fun readMemory(notes: MutableList<String>): Pair<Long, Long> {
        return runCatching {
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            info.totalMem to info.availMem
        }.getOrElse {
            notes.add("内存信息读取失败：${it.javaClass.simpleName}: ${it.message}")
            0L to 0L
        }
    }

    // ---------------------------------------------------------------------------------------
    // CPU frequencies (/sys/devices/system/cpu/cpuN/cpufreq/cpuinfo_max_freq)
    // ---------------------------------------------------------------------------------------

    /**
     * Returns one entry per readable `cpuN/cpufreq/cpuinfo_max_freq`, in numeric core order.
     * Cores whose node is missing, unreadable or non-positive are omitted. When no node is
     * readable the result is an empty list (never a fabricated frequency).
     */
    private fun readCpuMaxFrequencies(notes: MutableList<String>): List<Long> {
        val dirs = runCatching { cpuFreqRoot.listFiles() }.getOrNull()
        if (dirs == null) {
            notes.add("CPU 最高频率不可得：无法列出 ${cpuFreqRoot.path}（未提供或内核未导出 cpufreq）")
            return emptyList()
        }
        val cpuDirs = dirs.mapNotNull { dir ->
            val n = CPU_DIR_PATTERN.matchEntire(dir.name)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
            if (!dir.isDirectory) null else n to dir
        }.sortedBy { it.first }
        val freqs = ArrayList<Long>(cpuDirs.size)
        var unreadable = 0
        for ((_, dir) in cpuDirs) {
            val value = runCatching {
                File(File(dir, "cpufreq"), "cpuinfo_max_freq").readText().trim().toLongOrNull()
            }.getOrNull()
            if (value != null && value > 0L) freqs.add(value) else unreadable++
        }
        if (freqs.isEmpty()) {
            notes.add("CPU 最高频率不可得：${cpuDirs.size} 个 CPU 目录中无 cpufreq/cpuinfo_max_freq 可读（内核可能限制访问）")
        } else if (unreadable > 0) {
            notes.add("CPU 最高频率仅读到 ${freqs.size} 个核心，另有 $unreadable 个核心的 cpufreq/cpuinfo_max_freq 不可读或为 0")
        }
        return freqs
    }

    // ---------------------------------------------------------------------------------------
    // CPU model (/proc/cpuinfo then Build.SOC_MODEL on API 31+)
    // ---------------------------------------------------------------------------------------

    private fun readCpuModel(notes: MutableList<String>): String? {
        val fromProc = runCatching {
            if (!cpuInfoFile.isFile) return@runCatching null
            parseCpuInfoModel(cpuInfoFile.readLines())
        }.onFailure {
            notes.add("读取 ${cpuInfoFile.path} 失败：${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
        if (!fromProc.isNullOrBlank()) return fromProc

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val soc = Build.SOC_MODEL
            if (!soc.isNullOrBlank() && !soc.equals("unknown", ignoreCase = true)) return soc
        }
        notes.add("CPU 型号不可得：${cpuInfoFile.path} 无 Hardware/model name 且 Build.SOC_MODEL 未提供（需要 Android 12+）")
        return null
    }

    // ---------------------------------------------------------------------------------------
    // GPU (EGL14 offscreen pbuffer + GLES20)
    // ---------------------------------------------------------------------------------------

    private fun readGpu(notes: MutableList<String>): Triple<String?, String?, String> {
        val result = runCatching { gpuProbe.probe() }.getOrElse { e ->
            GpuProbe.Result(null, null, "GPU 信息不可得：EGL/GLES 探测异常 ${e.javaClass.simpleName}: ${e.message ?: "无详情"}")
        }
        if (result.vendor == null && result.renderer == null) {
            notes.add(result.note ?: "GPU 信息不可得")
        }
        return Triple(result.vendor, result.renderer, result.note ?: "GPU 信息不可得")
    }

    /** OpenGL ES version from `ActivityManager.deviceConfigurationInfo`, e.g. "3.2". Null if unknown. */
    private fun readGlEsVersion(notes: MutableList<String>): String? {
        return runCatching {
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val raw = am.deviceConfigurationInfo?.glEsVersion ?: return@runCatching null
            if (raw.isBlank() || raw == "0.0") return@runCatching null
            val parts = raw.split('.', limit = 2)
            val major = parts[0].toIntOrNull() ?: return@runCatching null
            val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
            String.format(Locale.ROOT, "%d.%d", major, minor)
        }.getOrElse {
            notes.add("OpenGL ES 版本读取失败：${it.javaClass.simpleName}: ${it.message}")
            null
        }
    }

    // ---------------------------------------------------------------------------------------
    // NNAPI (availability only)
    // ---------------------------------------------------------------------------------------

    /**
     * Returns (supported, note). The note always states that this is only a system declaration
     * and does not mean the Audio8 ONNX graphs can run on NNAPI.
     */
    private fun readNnapi(sdk: Int, notes: MutableList<String>): Pair<Boolean, String> {
        if (sdk < Build.VERSION_CODES.O_MR1) {
            return false to "NNAPI 不可用：Android SDK $sdk 低于 API 27（Android 8.1）。未声明支持，也不代表任何模型可运行。"
        }
        val hasFeature = runCatching {
            appContext.packageManager.hasSystemFeature(NEURAL_NETWORKS_FEATURE)
        }.getOrElse {
            notes.add("NNAPI 能力查询失败：${it.javaClass.simpleName}: ${it.message}")
            false
        }
        val apiNote = if (sdk >= Build.VERSION_CODES.S) {
            "API $sdk ≥ 31：已查询系统能力声明 $NEURAL_NETWORKS_FEATURE"
        } else {
            "API $sdk 在 27..30：仅按 API 存在性判断（该版本无专门的 PackageManager 能力常量），同时查询 $NEURAL_NETWORKS_FEATURE"
        }
        return if (hasFeature) {
            true to "NNAPI 可用性：$apiNote，系统声明支持 NNAPI。仅表示系统/驱动声明可用，不代表 Audio8 的 ONNX 模型或算子能委托或运行；NNAPI 后端为实验性，失败时回退 CPU。"
        } else {
            false to "NNAPI 不可用性：$apiNote，系统未声明 $NEURAL_NETWORKS_FEATURE（或该 ROM 未暴露此特性名）。未声明不代表其他加速方式可用；仅表示系统声明不支持。"
        }
    }

    // ---------------------------------------------------------------------------------------
    // Storage (app-private filesystem)
    // ---------------------------------------------------------------------------------------

    private fun readStorage(notes: MutableList<String>): Pair<Long, Long?> {
        return runCatching {
            val stat = StatFs(appContext.filesDir.path)
            val available = stat.availableBytes
            val total = stat.totalBytes
            available to (if (total > 0L) total else null)
        }.getOrElse {
            notes.add("存储信息读取失败（${appContext.filesDir.path}）：${it.javaClass.simpleName}: ${it.message}")
            0L to null
        }
    }

    companion object {
        /**
         * System feature name for NNAPI availability. It is intentionally a literal: it is not
         * exposed as a `PackageManager` constant in the public SDK (verified against android-34
         * and android-37 android.jar and AOSP PackageManager), so the platform is queried by name.
         */
        const val NEURAL_NETWORKS_FEATURE: String = "android.software.neuralnetworks"

        private val CPU_DIR_PATTERN = Regex("cpu(\\d+)")

        /**
         * Extracts the CPU model from `/proc/cpuinfo` lines. Prefers `Hardware` (ARM), then
         * `model name` (x86), then `Processor`. Returns null when none has a meaningful value.
         */
        fun parseCpuInfoModel(lines: List<String>): String? {
            var hardware: String? = null
            var modelName: String? = null
            var processor: String? = null
            for (raw in lines) {
                val idx = raw.indexOf(':')
                if (idx <= 0) continue
                val key = raw.substring(0, idx).trim().lowercase(Locale.ROOT)
                val value = raw.substring(idx + 1).trim()
                if (value.isEmpty()) continue
                when (key) {
                    "hardware" -> if (hardware == null) hardware = value
                    "model name" -> if (modelName == null) modelName = value
                    "processor" -> if (processor == null && !value.all { it.isDigit() }) processor = value
                }
            }
            return hardware ?: modelName ?: processor
        }
    }
}

/**
 * GPU string probe. Returns only what the driver reported; null fields stay null.
 * @property note explains how the strings were obtained or why they are unavailable.
 */
fun interface GpuProbe {
    fun probe(): Result

    data class Result(val vendor: String?, val renderer: String?, val note: String?)
}

/**
 * Queries `GL_VENDOR` / `GL_RENDERER` from a 1×1 EGL pbuffer using GLES 2.0 on the calling
 * thread. All EGL objects are released in a `finally` block; every EGL call result is checked.
 * No window or SurfaceView is required, so it also works before any UI exists.
 */
class EglGpuProbe : GpuProbe {
    override fun probe(): GpuProbe.Result {
        var display: EGLDisplay? = null
        var surface: EGLSurface? = null
        var context: EGLContext? = null
        var initialized = false
        var madeCurrent = false
        try {
            val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (dpy == null || dpy == EGL14.EGL_NO_DISPLAY) {
                return GpuProbe.Result(null, null, "GPU 信息不可得：eglGetDisplay 失败（EGL error 0x${Integer.toHexString(EGL14.eglGetError())}）")
            }
            display = dpy
            val major = IntArray(1)
            val minor = IntArray(1)
            if (!EGL14.eglInitialize(dpy, major, 0, minor, 0)) {
                return GpuProbe.Result(null, null, "GPU 信息不可得：eglInitialize 失败（EGL error 0x${Integer.toHexString(EGL14.eglGetError())}）")
            }
            initialized = true

            val configAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(dpy, configAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] < 1 || configs[0] == null) {
                return GpuProbe.Result(null, null, "GPU 信息不可得：eglChooseConfig 未找到 GLES2 pbuffer 配置（EGL error 0x${Integer.toHexString(EGL14.eglGetError())}）")
            }
            val config = configs[0]!!

            val pbufferAttribs = intArrayOf(
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE,
            )
            val surf = EGL14.eglCreatePbufferSurface(dpy, config, pbufferAttribs, 0)
            if (surf == null || surf == EGL14.EGL_NO_SURFACE) {
                return GpuProbe.Result(null, null, "GPU 信息不可得：eglCreatePbufferSurface 失败（EGL error 0x${Integer.toHexString(EGL14.eglGetError())}）")
            }
            surface = surf

            val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            val ctx = EGL14.eglCreateContext(dpy, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
            if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) {
                return GpuProbe.Result(null, null, "GPU 信息不可得：eglCreateContext(GLES2) 失败（EGL error 0x${Integer.toHexString(EGL14.eglGetError())}）")
            }
            context = ctx

            if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) {
                return GpuProbe.Result(null, null, "GPU 信息不可得：eglMakeCurrent 失败（EGL error 0x${Integer.toHexString(EGL14.eglGetError())}）")
            }
            madeCurrent = true

            val vendor = GLES20.glGetString(GLES20.GL_VENDOR)?.trim()?.takeIf { it.isNotEmpty() }
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER)?.trim()?.takeIf { it.isNotEmpty() }
            val glError = GLES20.glGetError()
            return if (vendor == null && renderer == null) {
                GpuProbe.Result(null, null, "GPU 信息不可得：GLES20.glGetString 未返回 GL_VENDOR/GL_RENDERER（glGetError=0x${Integer.toHexString(glError)}）")
            } else {
                GpuProbe.Result(vendor, renderer, "GPU 信息来自离屏 EGL pbuffer + GLES20.glGetString（GL_VENDOR/GL_RENDERER）；仅用于展示，未验证 NNAPI 委托")
            }
        } catch (e: Throwable) {
            if (e is VirtualMachineError && e !is StackOverflowError) throw e
            return GpuProbe.Result(null, null, "GPU 信息不可得：EGL/GLES 探测异常 ${e.javaClass.simpleName}: ${e.message ?: "无详情"}")
        } finally {
            if (display != null && display != EGL14.EGL_NO_DISPLAY) {
                if (madeCurrent) runCatching { EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT) }
                context?.let { runCatching { EGL14.eglDestroyContext(display, it) } }
                surface?.let { runCatching { EGL14.eglDestroySurface(display, it) } }
                if (initialized) runCatching { EGL14.eglTerminate(display) }
            }
        }
    }
}
