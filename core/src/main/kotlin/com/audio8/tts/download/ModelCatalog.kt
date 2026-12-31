package com.audio8.tts.download

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Thrown when a catalog, source override or file path fails validation. */
class ModelCatalogException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

@Serializable
data class MirrorSource(
    val id: String,
    val label: String,
    val urlTemplate: String,
    val domestic: Boolean = false,
    val repo: String = "",
    val revision: String = "",
) {
    /**
     * Builds the concrete URL for a file. `{revision}` uses [fileRevision] when given,
     * else [revision]. Unknown placeholders are rejected.
     */
    fun resolve(path: String, fileRevision: String? = null): String {
        val rev = fileRevision?.takeIf { it.isNotBlank() } ?: revision
        return urlTemplate
            .replace("{repo}", repo)
            .replace("{revision}", rev)
            .replace("{path}", path)
    }
}

@Serializable
data class ModelFile(
    val path: String,
    val size: Long,
    val sha256: String,
    val sourceRevisions: Map<String, String> = emptyMap(),
)

@Serializable
data class ModelPackage(
    val id: String,
    val displayName: String,
    val totalBytes: Long,
    val files: List<ModelFile>,
    val sources: List<MirrorSource>,
    val bundled: Boolean = false,
)

@Serializable
data class ModelCatalogDocument(
    val schemaVersion: Int = 1,
    val defaultSourceOrder: List<String> = emptyList(),
    val packages: List<ModelPackage> = emptyList(),
)

/**
 * Immutable model catalog. Produced from `model_catalog.json` (classpath resource) or an
 * external override supplied by the caller; runtime code never reads `.research`.
 */
class ModelCatalog private constructor(
    val packages: List<ModelPackage>,
    val defaultSourceOrder: List<String>,
) {
    private val byId: Map<String, ModelPackage> = packages.associateBy { it.id }

    val packageIds: List<String> get() = packages.map { it.id }

    fun pkg(id: String): ModelPackage = byId[id] ?: throw ModelCatalogException("未知模型包: $id（可用: ${packageIds.joinToString()}）")

    fun find(id: String): ModelPackage? = byId[id]

    /**
     * Sources for [packageId] in [order] (unknown ids are ignored), optionally dropping [disabled].
     * A source listed in [order] takes that position; a source omitted from [order] keeps its
     * position from [defaultSourceOrder] (and finally catalog order), so a partial user order
     * never buries a source that is temporarily disabled and later re-enabled.
     */
    fun orderedSources(packageId: String, order: List<String>? = null, disabled: Set<String> = emptySet()): List<MirrorSource> {
        val p = pkg(packageId)
        val wanted = (order ?: defaultSourceOrder).distinct()
        val defaults = defaultSourceOrder.distinct()
        fun rank(s: MirrorSource): Int {
            val explicit = wanted.indexOf(s.id)
            if (explicit >= 0) return explicit
            val byDefault = defaults.indexOf(s.id)
            return if (byDefault >= 0) byDefault else Int.MAX_VALUE
        }
        // Distinct sources in catalog order, stably sorted by their rank (explicit order first,
        // then the default position for every source the order did not mention).
        return p.sources
            .distinctBy { it.id }
            .filter { it.id !in disabled }
            .sortedBy { rank(it) }
    }

    /**
     * Applies an external override: [sourceOrder] replaces the default order and
     * [disabledSources] removes sources. Returns a new catalog; this instance is unchanged.
     */
    fun withSourceOrder(order: List<String>, disabledSources: Set<String> = emptySet()): ModelCatalog {
        if (order.any { it.isBlank() }) throw ModelCatalogException("源顺序中包含空 id")
        val known = packages.flatMap { p -> p.sources.map { it.id } }.toSet()
        val unknown = order.filter { it !in known }
        if (unknown.isNotEmpty()) throw ModelCatalogException("源顺序包含未知源: $unknown")
        val unique = order.distinct()
        // Unmentioned sources keep their default (then catalog) position instead of being dropped.
        val merged = (unique + defaultSourceOrder + known).distinct().filter { it !in disabledSources }
        return ModelCatalog(packages, merged)
    }

    /** Parses and validates JSON. Every failure is reported as [ModelCatalogException]. */
    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = false
            encodeDefaults = true
        }

        fun fromJson(text: String): ModelCatalog {
            val doc = try {
                json.decodeFromString(ModelCatalogDocument.serializer(), text)
            } catch (e: Exception) {
                throw ModelCatalogException("模型清单 JSON 解析失败: ${e.message}", e)
            }
            return fromDocument(doc)
        }

        fun fromDocument(doc: ModelCatalogDocument): ModelCatalog {
            if (doc.schemaVersion != 1) throw ModelCatalogException("不支持的清单版本: ${doc.schemaVersion}")
            if (doc.packages.isEmpty()) throw ModelCatalogException("模型清单为空")
            val ids = HashSet<String>()
            val cleaned = doc.packages.map { p ->
                if (p.id.isBlank() || !ids.add(p.id)) throw ModelCatalogException("模型包 id 为空或重复: '${p.id}'")
                if (p.files.isEmpty()) throw ModelCatalogException("模型包 ${p.id} 没有文件")
                if (p.sources.isEmpty()) throw ModelCatalogException("模型包 ${p.id} 没有下载源")
                val paths = HashSet<String>()
                var total = 0L
                for (f in p.files) {
                    if (!isSafeRelativePath(f.path)) throw ModelCatalogException("模型包 ${p.id} 含不安全路径: '${f.path}'")
                    if (!paths.add(f.path)) throw ModelCatalogException("模型包 ${p.id} 路径重复: ${f.path}")
                    if (f.size <= 0) throw ModelCatalogException("模型包 ${p.id}/${f.path} 大小非法: ${f.size}")
                    if (!SHA256_PATTERN.matches(f.sha256)) throw ModelCatalogException("模型包 ${p.id}/${f.path} sha256 非 64 位小写十六进制")
                    total = Math.addExact(total, f.size)
                    for ((sid, rev) in f.sourceRevisions) {
                        if (rev.isBlank() || rev.any { it.isWhitespace() || it == '/' || it == '?' || it == '#' }) {
                            throw ModelCatalogException("模型包 ${p.id}/${f.path} 源 $sid 的 revision 非法")
                        }
                    }
                }
                if (total != p.totalBytes) throw ModelCatalogException("模型包 ${p.id} totalBytes=${p.totalBytes} 与文件合计 $total 不一致")
                val sids = HashSet<String>()
                for (s in p.sources) {
                    if (s.id.isBlank() || !sids.add(s.id)) throw ModelCatalogException("模型包 ${p.id} 源 id 为空或重复: '${s.id}'")
                    if (s.label.isBlank()) throw ModelCatalogException("源 ${s.id} 缺少 label")
                    val template = s.urlTemplate
                    if (!template.startsWith("https://") && !template.startsWith("http://")) {
                        throw ModelCatalogException("源 ${s.id} urlTemplate 必须为 http(s) URL")
                    }
                    if (!template.contains("{path}")) throw ModelCatalogException("源 ${s.id} urlTemplate 缺少 {path}")
                    if (template.any { it.isWhitespace() }) throw ModelCatalogException("源 ${s.id} urlTemplate 含空白")
                    val placeholders = Regex("[{]([A-Za-z_]+)[}]").findAll(template).map { it.groupValues[1] }.toSet()
                    val unknown = placeholders - setOf("repo", "revision", "path")
                    if (unknown.isNotEmpty()) throw ModelCatalogException("源 ${s.id} urlTemplate 含未知占位符: $unknown")
                    if ("{repo}" in placeholders && s.repo.isBlank()) throw ModelCatalogException("源 ${s.id} 缺少 repo")
                    if ("{revision}" in placeholders && s.revision.isBlank()) throw ModelCatalogException("源 ${s.id} 缺少 revision")
                }
                p
            }
            val allIds = cleaned.flatMap { p -> p.sources.map { it.id } }.toSet()
            val order = doc.defaultSourceOrder.distinct()
            val unknown = order.filter { it !in allIds }
            if (unknown.isNotEmpty()) throw ModelCatalogException("defaultSourceOrder 含未知源: $unknown")
            return ModelCatalog(cleaned, order)
        }

        /** Loads the bundled resource `model_catalog.json`. */
        fun fromResource(name: String = "/model_catalog.json"): ModelCatalog {
            val stream = ModelCatalog::class.java.getResourceAsStream(name)
                ?: throw ModelCatalogException("找不到内置模型清单资源: $name")
            val text = stream.use { it.readBytes().toString(Charsets.UTF_8) }
            return fromJson(text)
        }

        /** True for a relative POSIX path with no empty, `.` or `..` segments and no drive/colon. */
        fun isSafeRelativePath(path: String): Boolean {
            if (path.isEmpty() || path.length > 240) return false
            if (path.startsWith("/") || path.contains('\\') || path.contains(':') || path.contains('\u0000')) return false
            if (path.any { it.code < 32 }) return false
            return path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
        }

        private val SHA256_PATTERN = Regex("^[0-9a-f]{64}$")
    }
}
