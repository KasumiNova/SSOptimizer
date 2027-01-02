package sso

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.util.TreeMap
import java.util.TreeSet

abstract class ModuleAuditInput {

    @get:Input
    abstract val modulePath: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classesDirs: ConfigurableFileCollection

}

abstract class AuditGlCallsTask : DefaultTask() {

    companion object {

        private const val SSO_RENDER_MODULE = ":modules:features:sso-render"
        val SSO_RENDER_FORBIDDEN_PREFIXES = listOf(
            "org/lwjgl/opengl/",
            "github/kasuminova/flare2d/bridge/opengl/mirror/"
        )

    }

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val allowlistFile: RegularFileProperty

    @get:Nested
    abstract val moduleInputs: ListProperty<ModuleAuditInput>

    @get:Input
    abstract val generatedBridgeModule: Property<String>

    @get:Optional
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val generatedBridgeJavaDir: DirectoryProperty

    @get:Input
    abstract val failOnViolation: Property<Boolean>

    @get:OutputFile
    abstract val reportOutputFile: RegularFileProperty

    @TaskAction
    fun runAudit() {
        val allowlistPath = allowlistFile.get().asFile
        if (!allowlistPath.isFile) {
            throw GradleException("GL 调用审计白名单不存在：${allowlistPath.absolutePath}")
        }
        val allowlist = try {
            GlCallAuditAllowlistParser.parseFile(allowlistPath)
        } catch (e: IllegalArgumentException) {
            throw GradleException(e.message ?: "GL 调用审计白名单校验失败", e)
        }

        val scanned = TreeMap<ModuleClassKey, MutableSet<GlCallSite>>()
        val renderForbiddenHits = TreeMap<ModuleClassKey, MutableSet<GlCallSite>>()
        for (input in moduleInputs.get().sortedBy { it.modulePath.get() }) {
            val modulePath = input.modulePath.get()
            for (classesDir in input.classesDirs.files) {
                val moduleHits = GlCallBytecodeScanner.scanClassesDir(classesDir)
                for ((className, sites) in moduleHits) {
                    scanned.computeIfAbsent(ModuleClassKey(modulePath, className)) { TreeSet() }.addAll(sites)
                }
                if (modulePath == SSO_RENDER_MODULE) {
                    val forbidden = GlCallBytecodeScanner.scanClassesDir(classesDir, SSO_RENDER_FORBIDDEN_PREFIXES)
                    for ((className, sites) in forbidden) {
                        renderForbiddenHits.computeIfAbsent(ModuleClassKey(modulePath, className)) { TreeSet() }.addAll(sites)
                    }
                }
            }
        }

        val generatedMirrors = collectGeneratedMirrors()
        val report = GlCallAuditEvaluator.evaluate(scanned, generatedMirrors, allowlist)
        val summaryText = formatSummary(report, includeDetails = !failOnViolation.get())

        for (line in summaryText.lineSequence()) {
            if (line.isNotEmpty()) {
                logger.lifecycle(line)
            }
        }

        if (failOnViolation.get() && (report.hasFailures || renderForbiddenHits.isNotEmpty())) {
            val message = buildString {
                appendLine("LWJGL 直接调用字节码审计未通过（白名单：${allowlistPath.name}）：")
                if (renderForbiddenHits.isNotEmpty()) {
                    appendLine("  [sso-render 禁止直接调用 org.lwjgl.opengl.* 或 bridge mirror.*] 共 ${renderForbiddenHits.size} 个类：")
                    for ((key, sites) in renderForbiddenHits) {
                        val sample = sites.take(4).joinToString("; ") {
                            "${it.sourceMethod} -> ${it.targetOwner.substringAfterLast('.')}.${it.targetMember}"
                        }
                        val more = if (sites.size > 4) " ... (+${sites.size - 4})" else ""
                        appendLine("    - $key [$sample$more]")
                    }
                }
                if (report.unauthorized.isNotEmpty()) {
                    appendLine("  [未登记的直接调用] 共 ${report.unauthorized.size} 个类：")
                    for (item in report.unauthorized) {
                        val sample = item.sites.take(4).joinToString("; ") {
                            "${it.sourceMethod} -> ${it.targetOwner.substringAfterLast('.')}.${it.targetMember}"
                        }
                        val more = if (item.sites.size > 4) " ... (+${item.sites.size - 4})" else ""
                        appendLine("    - ${item.key} [$sample$more]")
                    }
                }
                if (report.staleEntries.isNotEmpty()) {
                    appendLine("  [已过期或冗余的白名单条目] 共 ${report.staleEntries.size} 项：")
                    for (stale in report.staleEntries) {
                        appendLine("    - ${stale.entry.key}（${stale.reason}）")
                    }
                }
            }
            throw GradleException(message)
        }

        val outFile = reportOutputFile.get().asFile
        outFile.parentFile?.mkdirs()
        outFile.writeText(formatSummary(report, includeDetails = true), Charsets.UTF_8)
    }

    private fun collectGeneratedMirrors(): Set<ModuleClassKey> {
        val dir = generatedBridgeJavaDir.orNull?.asFile ?: return emptySet()
        if (!dir.isDirectory) {
            return emptySet()
        }
        val modulePath = generatedBridgeModule.get()
        val rootPath = dir.toPath()
        val mirrors = TreeSet<ModuleClassKey>()
        dir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".java") }
            .forEach { file ->
                val rel = rootPath.relativize(file.toPath()).toString().replace(File.separatorChar, '/')
                val fqcn = rel.removeSuffix(".java").replace('/', '.')
                mirrors.add(ModuleClassKey(modulePath, fqcn))
            }
        return mirrors
    }

    private fun formatSummary(report: GlCallAuditReport, includeDetails: Boolean): String {
        val byCategory = TreeMap<GlCallCategory, Int>()
        val byPhase = TreeMap<String, Int>()
        for (entry in report.activeEntries.keys) {
            byCategory[entry.category] = (byCategory[entry.category] ?: 0) + 1
            byPhase[entry.targetPhase] = (byPhase[entry.targetPhase] ?: 0) + 1
        }
        return buildString {
            appendLine(
                "[gl-audit] 已扫描生效白名单类=${report.activeEntries.size}，生成镜像类=${report.generatedMirrorHits.size}，" +
                    "未授权=${report.unauthorized.size}，过期条目=${report.staleEntries.size}"
            )
            if (includeDetails) {
                appendLine("[gl-audit] 按分类统计：${byCategory.entries.joinToString(", ") { "${it.key.wireName}=${it.value}" }}")
                appendLine("[gl-audit] 按目标阶段统计：${byPhase.entries.joinToString(", ") { "${it.key}=${it.value}" }}")
                if (report.unauthorized.isNotEmpty()) {
                    appendLine("[gl-audit] 未授权明细（共 ${report.unauthorized.size}）：")
                    for (item in report.unauthorized) {
                        val targets = item.sites.map { "${it.targetOwner.substringAfterLast('.')}.${it.targetMember}" }
                            .distinct()
                            .take(5)
                            .joinToString(", ")
                        appendLine("  UNAUTH ${item.key} -> [$targets]")
                    }
                }
                if (report.staleEntries.isNotEmpty()) {
                    appendLine("[gl-audit] 过期条目明细（共 ${report.staleEntries.size}）：")
                    for (stale in report.staleEntries) {
                        appendLine("  STALE  ${stale.entry.key} (${stale.reason})")
                    }
                }
            }
        }
    }

}
