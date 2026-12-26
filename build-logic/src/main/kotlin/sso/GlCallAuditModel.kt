package sso

import com.google.gson.Gson
import com.google.gson.JsonParseException
import java.io.File
import java.util.TreeMap
import java.util.TreeSet

enum class GlCallCategory(val wireName: String) {
    GL_BACKEND("gl-backend"),
    WINDOW_HOST("window-host"),
    BRIDGE_MIRROR("bridge-mirror"),
    BRIDGE_INTERPRETER("bridge-interpreter"),
    DIRECT_REQUIRED("direct-required"),
    NATIVE_INTEROP("native-interop"),
    LEGACY_MIGRATE("legacy-migrate");

    companion object {
        private val BY_WIRE = entries.associateBy { it.wireName }

        fun parse(raw: String): GlCallCategory =
            BY_WIRE[raw] ?: throw IllegalArgumentException("未知的 GL 审计分类：$raw")
    }
}

data class ModuleClassKey(
    val module: String,
    val className: String
) : Comparable<ModuleClassKey> {
    override fun compareTo(other: ModuleClassKey): Int =
        compareValuesBy(this, other, ModuleClassKey::module, ModuleClassKey::className)

    override fun toString(): String = "$module::$className"
}

data class GlCallAllowlistEntry(
    val module: String,
    val className: String,
    val category: GlCallCategory,
    val targetPhase: String,
    val responsibility: String,
    val verifyScope: String
) {
    val key: ModuleClassKey get() = ModuleClassKey(module, className)
}

data class UnauthorizedGlCall(
    val key: ModuleClassKey,
    val sites: Set<GlCallSite>
)

data class StaleAllowlistEntry(
    val entry: GlCallAllowlistEntry,
    val reason: String
)

data class GlCallAuditReport(
    val unauthorized: List<UnauthorizedGlCall>,
    val staleEntries: List<StaleAllowlistEntry>,
    val activeEntries: Map<GlCallAllowlistEntry, Set<GlCallSite>>,
    val generatedMirrorHits: Set<ModuleClassKey>
) {
    val hasFailures: Boolean get() = unauthorized.isNotEmpty() || staleEntries.isNotEmpty()
}

object GlCallAuditAllowlistParser {
    private val VALID_PHASES = setOf("keep", "P1", "P2", "P3", "P4")
    private val GSON = Gson()

    private class RawFile {
        var entries: List<RawEntry?>? = null
    }

    private class RawEntry {
        var module: String? = null
        var className: String? = null
        var category: String? = null
        var targetPhase: String? = null
        var responsibility: String? = null
        var verifyScope: String? = null
    }

    fun parseFile(file: File): List<GlCallAllowlistEntry> =
        parseJson(file.readText(Charsets.UTF_8))

    fun parseJson(json: String): List<GlCallAllowlistEntry> {
        val raw = try {
            GSON.fromJson(json, RawFile::class.java)
        } catch (e: JsonParseException) {
            throw IllegalArgumentException("无法解析 GL 审计白名单 JSON：${e.message}", e)
        } ?: throw IllegalArgumentException("GL 审计白名单内容为空")

        val rawEntries = raw.entries ?: throw IllegalArgumentException("GL 审计白名单缺少 entries 数组")
        val seenKeys = hashSetOf<ModuleClassKey>()
        val result = ArrayList<GlCallAllowlistEntry>(rawEntries.size)

        for ((index, item) in rawEntries.withIndex()) {
            if (item == null) {
                throw IllegalArgumentException("白名单第 $index 项为空（null）")
            }
            val module = item.module?.trim().orEmpty()
            val className = item.className?.trim().orEmpty()
            val categoryRaw = item.category?.trim().orEmpty()
            val targetPhase = item.targetPhase?.trim().orEmpty()
            val responsibility = item.responsibility?.trim().orEmpty()
            val verifyScope = item.verifyScope?.trim().orEmpty()

            if (module.isEmpty() || !module.startsWith(':') || module.any { it.isWhitespace() }) {
                throw IllegalArgumentException("白名单第 $index 项的 module 格式无效：$module")
            }
            if (className.isEmpty() || '*' in className || '$' in className || '.' !in className || className.any { it.isWhitespace() }) {
                throw IllegalArgumentException("白名单第 $index 项的 className 必须为精确顶层类全限定名，禁止通配符或嵌套类名：$className")
            }
            val category = try {
                GlCallCategory.parse(categoryRaw)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("白名单第 $index 项（$className）分类无效：${e.message}", e)
            }
            if (targetPhase !in VALID_PHASES) {
                throw IllegalArgumentException("白名单第 $index 项的 targetPhase 无效：$targetPhase")
            }
            if (category == GlCallCategory.LEGACY_MIGRATE && targetPhase == "keep") {
                throw IllegalArgumentException("白名单第 $index 项（$className）属于 legacy-migrate，必须指定迁移阶段 P1~P4")
            }
            if (responsibility.isEmpty()) {
                throw IllegalArgumentException("白名单第 $index 项（$className）缺少 responsibility 说明")
            }
            if (verifyScope.isEmpty()) {
                throw IllegalArgumentException("白名单第 $index 项（$className）缺少 verifyScope 说明")
            }

            val entry = GlCallAllowlistEntry(
                module = module,
                className = className,
                category = category,
                targetPhase = targetPhase,
                responsibility = responsibility,
                verifyScope = verifyScope
            )
            if (!seenKeys.add(entry.key)) {
                throw IllegalArgumentException("白名单中存在重复登记：${entry.key}")
            }
            result.add(entry)
        }
        return result
    }
}

object GlCallAuditEvaluator {
    fun evaluate(
        scannedCalls: Map<ModuleClassKey, Set<GlCallSite>>,
        generatedMirrors: Set<ModuleClassKey>,
        allowlist: List<GlCallAllowlistEntry>
    ): GlCallAuditReport {
        val allowlistByKey = linkedMapOf<ModuleClassKey, GlCallAllowlistEntry>()
        for (entry in allowlist) {
            if (allowlistByKey.putIfAbsent(entry.key, entry) != null) {
                throw IllegalArgumentException("白名单包含重复键：${entry.key}")
            }
        }
        val unauthorized = mutableListOf<UnauthorizedGlCall>()
        val active = linkedMapOf<GlCallAllowlistEntry, Set<GlCallSite>>()
        val generatedHits = TreeSet<ModuleClassKey>()
        val matchedKeys = hashSetOf<ModuleClassKey>()

        for ((key, sites) in TreeMap(scannedCalls)) {
            if (sites.isEmpty()) {
                continue
            }
            if (key in generatedMirrors) {
                generatedHits.add(key)
                continue
            }
            val entry = allowlistByKey[key]
            if (entry != null) {
                matchedKeys.add(key)
                active[entry] = sites
            } else {
                unauthorized.add(UnauthorizedGlCall(key, sites))
            }
        }

        val stale = mutableListOf<StaleAllowlistEntry>()
        for (entry in allowlist) {
            if (entry.key in generatedMirrors) {
                stale.add(StaleAllowlistEntry(entry, "该类属于构建期自动生成镜像，无需手工登记在白名单中"))
            } else if (entry.key !in matchedKeys) {
                stale.add(StaleAllowlistEntry(entry, "字节码中已不再存在对 LWJGL OpenGL/GLU 的直接调用，请同步删除该白名单条目"))
            }
        }

        return GlCallAuditReport(
            unauthorized = unauthorized,
            staleEntries = stale,
            activeEntries = active,
            generatedMirrorHits = generatedHits
        )
    }
}
