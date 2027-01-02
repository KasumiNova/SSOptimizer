package sso

import net.fabricmc.mappingio.MappingReader
import net.fabricmc.mappingio.tree.MemoryMappingTree
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.bundling.Jar
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream

/**
 * 负责三级映射解析（显式路径 / 私有映射仓 / 公开最小子集）并注册子集维护与等价验证任务。
 */
class MappingPlugin : Plugin<Project> {

    override fun apply(project: Project) {
        val ext = project.extensions.create("ssoMapping", MappingExtension::class.java)
        val abi = LocalProperties.resolve(
            project = project,
            gradleProperties = listOf("standalone.gameAbi", "ssoptimizer.gameAbi"),
            envVariables = listOf("SSOPTIMIZER_GAME_ABI"),
            localProperties = listOf("standalone.gameAbi", "ssoptimizer.gameAbi")
        ) ?: DEFAULT_GAME_ABI
        require(abi.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*"))) { "无效的游戏 ABI：$abi" }
        ext.gameAbi.convention(abi)
        ext.subsetFile.convention(project.layout.projectDirectory.file(ext.gameAbi.map { "mappings/$it-subset.tiny.gz" }))
        ext.allowSubsetDev.convention(
            project.providers.gradleProperty("ssoptimizer.allowSubsetDev").map { it.equals("true", ignoreCase = true) }.orElse(false)
        )

        ext.resolvedProvider = project.providers.provider {
            val currentAbi = ext.gameAbi.get()
            val target = GameTargets.find(currentAbi)
                ?: GameTarget(abi = currentAbi, version = currentAbi, shortId = currentAbi.replace("-", ""))
            resolveMappingForTarget(project, target, currentAbi, ext.subsetFile.get().asFile)
        }

        // 导出纯 Gradle API 类型属性，便于 apply(from = ...) 独立脚本安全消费。
        project.extensions.extraProperties["ssoMapping.gameAbi"] = ext.gameAbi
        project.extensions.extraProperties["ssoMapping.mappingFile"] = ext.mappingFile
        project.extensions.extraProperties["ssoMapping.isSubset"] = ext.isSubset
        project.extensions.extraProperties["ssoMapping.sourceDescription"] = ext.sourceDescription
        project.extensions.extraProperties["ssoMapping.allowSubsetDev"] = ext.allowSubsetDev

        registerSubsetTasks(project, ext)
    }

    private fun registerSubsetTasks(project: Project, ext: MappingExtension) {
        val subsetToolClasspath = createRuntimeJarConfiguration(project, "mappingSubsetTool", transitive = true)
        project.dependencies.add(subsetToolClasspath.name, project.project(":tools:mapping-subset"))

        val testScanModules = listOf(
            ":modules:common:sso-core",
            ":modules:features:sso-combat",
            ":modules:features:sso-render",
            ":modules:features:sso-font",
            ":modules:features:sso-ime",
            ":modules:features:sso-save",
            ":modules:platform:sso-app"
        )
        val compilerDirectivesTemplate = project.layout.projectDirectory
            .file("modules/platform/sso-standalone/src/main/resources/ssoptimizer/compiler-directives-named.json")
            .asFile

        project.tasks.register("updateSubsetMapping", JavaExec::class.java) {
            group = "mapping"
            description = "根据当前全量映射与项目产物重新投影写入公开最小映射子集"
            dependsOn(
                ":modules:platform:sso-app:standalonePayload",
                ":modules:platform:sso-host-standalone:obfJar",
                ":modules:features:sso-save:saveBenchClasses",
                ":prepareNamedGameJars"
            )
            for (subPath in testScanModules) {
                dependsOn("$subPath:testClasses")
            }
            classpath(subsetToolClasspath)
            mainClass.set("github.kasuminova.ssoptimizer.tool.mapping.MappingSubsetMain")
            maxHeapSize = "3g"
            doFirst {
                val resolved = ext.resolvedProvider.get()
                if (resolved.isSubset) {
                    throw GradleException(
                        "updateSubsetMapping 需要全量映射，当前仅解析到公开最小子集 (${resolved.file.absolutePath})。" +
                            "请通过 -Pssoptimizer.mapping / -Pssoptimizer.privateMappingDir 或 local.properties 配置全量映射。"
                    )
                }
                if (!resolved.file.isFile) {
                    throw GradleException("全量映射文件不存在：${resolved.file.absolutePath}")
                }
                val workspace = project.extensions.getByType(GameWorkspaceExtension::class.java)
                val payloadJar = project.project(":modules:platform:sso-app")
                    .tasks.named("standalonePayload", Jar::class.java).get().archiveFile.get().asFile
                val hostObfJar = project.project(":modules:platform:sso-host-standalone")
                    .tasks.named("obfJar", Jar::class.java).get().archiveFile.get().asFile
                val scanTargets = mutableListOf(payloadJar, hostObfJar)
                for (subPath in testScanModules) {
                    val testDir = project.project(subPath).layout.buildDirectory.dir("classes/java/test").get().asFile
                    if (testDir.isDirectory) {
                        scanTargets.add(testDir)
                    }
                }
                val saveBenchDir = project.project(":modules:features:sso-save")
                    .layout.buildDirectory.dir("classes/java/saveBench").get().asFile
                if (saveBenchDir.isDirectory) {
                    scanTargets.add(saveBenchDir)
                }

                val mode = project.providers.gradleProperty("ssoptimizer.subset.mode").orElse("minimal").get()
                if (!compilerDirectivesTemplate.isFile) {
                    throw GradleException("编译器指令模板文件不存在：${compilerDirectivesTemplate.absolutePath}")
                }
                val arguments = mutableListOf(
                    "project",
                    "--full", resolved.file.absolutePath,
                    "--output", ext.subsetFile.get().asFile.absolutePath,
                    "--compiler-directives", compilerDirectivesTemplate.absolutePath,
                    "--mode", mode
                )
                for (namedJar in workspace.namedCoreJars.files.sortedBy { it.name }) {
                    arguments.add("--named-game")
                    arguments.add(namedJar.absolutePath)
                }
                for (target in scanTargets) {
                    arguments.add("--scan")
                    arguments.add(target.absolutePath)
                }
                args(arguments)
            }
        }

        project.tasks.register("verifySubsetReobf") {
            group = "verification"
            description = "分别使用全量映射与公开最小子集执行重混淆并校验 payload.jar、host.jar 与 compiler-directives.json 完全等价"
            mustRunAfter("updateSubsetMapping")
            dependsOn(
                ":modules:platform:sso-app:standalonePayload",
                ":modules:platform:sso-host-standalone:obfJar",
                ":modules:common:sso-util:jar",
                ":modules:common:sso-json:jar",
                ":modules:common:stride:jar",
                ":modules:common:flare2d:jar",
                ":modules:common:flare2d-glbridge:jar",
                ":tools:reobf:jar",
                ":tools:mapping-subset:jar",
                ":prepareNamedGameJars",
                ":prepareLwjglyCompileJar"
            )
            doLast {
                val resolved = ext.resolvedProvider.get()
                if (resolved.isSubset) {
                    throw GradleException(
                        "verifySubsetReobf 需要同时具备全量映射与公开子集，当前仅解析到公开子集。" +
                            "请通过 -Pssoptimizer.mapping / -Pssoptimizer.privateMappingDir 或 local.properties 配置全量映射。"
                    )
                }
                val subset = ext.subsetFile.get().asFile
                if (!resolved.file.isFile) {
                    throw GradleException("全量映射文件不存在：${resolved.file.absolutePath}")
                }
                if (!subset.isFile) {
                    throw GradleException("公开最小子集文件不存在：${subset.absolutePath}，请先执行 ./gradlew updateSubsetMapping。")
                }

                val workspace = project.extensions.getByType(GameWorkspaceExtension::class.java)
                val reobfClasspath = project.configurations.getByName("releaseReobfTool").files
                val subsetToolFiles = subsetToolClasspath.files
                val utilJar = project.project(":modules:common:sso-util")
                    .tasks.named("jar", Jar::class.java).get().archiveFile.get().asFile
                val ssoJsonJar = project.project(":modules:common:sso-json")
                    .tasks.named("jar", Jar::class.java).get().archiveFile.get().asFile
                val strideJar = project.project(":modules:common:stride")
                    .tasks.named("jar", Jar::class.java).get().archiveFile.get().asFile
                val flare2dJar = project.project(":modules:common:flare2d")
                    .tasks.named("jar", Jar::class.java).get().archiveFile.get().asFile
                val flare2dGlBridgeJar = project.project(":modules:common:flare2d-glbridge")
                    .tasks.named("jar", Jar::class.java).get().archiveFile.get().asFile
                val payloadInput = project.project(":modules:platform:sso-app")
                    .tasks.named("standalonePayload", Jar::class.java).get().archiveFile.get().asFile
                val hostInput = project.project(":modules:platform:sso-host-standalone")
                    .tasks.named("obfJar", Jar::class.java).get().archiveFile.get().asFile

                val namedJars = workspace.namedCoreJars.files.sortedBy { it.name }
                val gameJars = workspace.obfCoreJars.files.sortedBy { it.name }
                val hostLibraries = project.configurations.getByName("standaloneObfSystemLibraries").files
                    .filterNot { file ->
                        val lower = file.name.lowercase()
                        lower.startsWith("lwjgl") || lower.startsWith("lwjgly")
                    } + project.configurations.getByName("standaloneObfGameLibraries").files
                val libraries = (
                    workspace.gameLibraryJars.files +
                        workspace.lwjglyCompileJar.files +
                        hostLibraries +
                        workspace.xstreamLibraryFiles.files +
                        utilJar +
                        ssoJsonJar +
                        strideJar +
                        flare2dJar +
                        flare2dGlBridgeJar
                    ).distinct().sortedBy { it.name }

                val workDir = project.layout.buildDirectory.dir("verify-subset-reobf").get().asFile
                val fullDir = File(workDir, "full").apply { mkdirs() }
                val subsetDir = File(workDir, "subset").apply { mkdirs() }

                val javaBin = File(
                    System.getProperty("java.home"),
                    if (System.getProperty("os.name").lowercase().contains("win")) "bin/java.exe" else "bin/java"
                ).absolutePath

                fun runReobf(mappingFile: File, inputJar: File, outputJar: File) {
                    val args = buildList {
                        add("--mapping")
                        add(mappingFile.absolutePath)
                        add("--input")
                        add(inputJar.absolutePath)
                        add("--output")
                        add(outputJar.absolutePath)
                        for (jar in namedJars) {
                            add("--named")
                            add(jar.absolutePath)
                        }
                        for (jar in gameJars) {
                            add("--game")
                            add(jar.absolutePath)
                        }
                        for (jar in libraries) {
                            add("--classpath")
                            add(jar.absolutePath)
                        }
                    }
                    runJavaTool(
                        javaBin = javaBin,
                        jvmArgs = listOf("-Xmx3g"),
                        classpath = reobfClasspath,
                        mainClass = "github.kasuminova.ssoptimizer.reobf.ReobfMain",
                        args = args,
                        errorPrefix = "ReobfMain 执行失败 (mapping=${mappingFile.name}, input=${inputJar.name})"
                    )
                }

                fun runVerify(label: String, fullOut: File, subsetOut: File) {
                    val outputText = runJavaTool(
                        javaBin = javaBin,
                        jvmArgs = emptyList(),
                        classpath = subsetToolFiles,
                        mainClass = "github.kasuminova.ssoptimizer.tool.mapping.MappingSubsetMain",
                        args = listOf("verify-reobf", "--full-jar", fullOut.absolutePath, "--subset-jar", subsetOut.absolutePath),
                        errorPrefix = "verifySubsetReobf 失败 ($label)"
                    )
                    if (outputText.isNotBlank()) {
                        project.logger.lifecycle("[$label] ${outputText.trim()}")
                    }
                }

                for ((name, inputJar) in listOf("payload.jar" to payloadInput, "host.jar" to hostInput)) {
                    val fullOut = File(fullDir, name)
                    val subsetOut = File(subsetDir, name)
                    runReobf(resolved.file, inputJar, fullOut)
                    runReobf(subset, inputJar, subsetOut)
                    runVerify(name, fullOut, subsetOut)
                }

                if (!compilerDirectivesTemplate.isFile) {
                    throw GradleException("编译器指令模板文件不存在：${compilerDirectivesTemplate.absolutePath}")
                }
                val fullDirectivesOut = File(fullDir, "compiler-directives.json")
                val subsetDirectivesOut = File(subsetDir, "compiler-directives.json")
                for ((mappingFile, outFile) in listOf(resolved.file to fullDirectivesOut, subset to subsetDirectivesOut)) {
                    runJavaTool(
                        javaBin = javaBin,
                        jvmArgs = emptyList(),
                        classpath = reobfClasspath,
                        mainClass = "github.kasuminova.ssoptimizer.reobf.CompilerDirectivesReobf",
                        args = listOf(
                            "--mapping",
                            mappingFile.absolutePath,
                            "--input",
                            compilerDirectivesTemplate.absolutePath,
                            "--output",
                            outFile.absolutePath
                        ),
                        errorPrefix = "CompilerDirectivesReobf 执行失败 (mapping=${mappingFile.name})"
                    )
                }
                val fullDirectivesBytes = Files.readAllBytes(fullDirectivesOut.toPath())
                val subsetDirectivesBytes = Files.readAllBytes(subsetDirectivesOut.toPath())
                if (!fullDirectivesBytes.contentEquals(subsetDirectivesBytes)) {
                    val minLen = minOf(fullDirectivesBytes.size, subsetDirectivesBytes.size)
                    var firstDiff = minLen
                    for (i in 0 until minLen) {
                        if (fullDirectivesBytes[i] != subsetDirectivesBytes[i]) {
                            firstDiff = i
                            break
                        }
                    }
                    throw GradleException(
                        "verifySubsetReobf 失败 (compiler-directives.json)：全量映射与公开子集产出字节不一致 " +
                            "(full=${fullDirectivesBytes.size} bytes, subset=${subsetDirectivesBytes.size} bytes, firstDiffOffset=$firstDiff, " +
                            "full=${fullDirectivesOut.absolutePath}, subset=${subsetDirectivesOut.absolutePath})"
                    )
                }
                project.logger.lifecycle("[compiler-directives.json] 逐字节等价性验证通过：共 ${fullDirectivesBytes.size} 字节，零差异。")
                project.logger.lifecycle("✓ verifySubsetReobf 通过：全量映射与公开子集产出的 payload.jar、host.jar、compiler-directives.json 完全等价。")
            }
        }
    }

    companion object {

        private const val DEFAULT_GAME_ABI = "windows-0985-rc10"

        internal fun resolveMappingForTarget(
            project: Project,
            target: GameTarget,
            primaryAbi: String,
            subsetFile: File = project.layout.projectDirectory.file("mappings/${target.abi}-subset.tiny.gz").asFile
        ): ResolvedMapping {
            val abi = target.abi
            val shortUpper = target.shortId.uppercase()
            val abiEnvSuffix = abi.uppercase().replace('-', '_')
            val targetExplicit = LocalProperties.resolve(
                project = project,
                gradleProperties = listOf(
                    "ssoptimizer.mapping.$abi",
                    "ssoptimizer.mapping.${target.shortId}",
                    "standalone.mapping.$abi",
                    "standalone.mapping.${target.shortId}"
                ),
                envVariables = listOf(
                    "SSOPTIMIZER_MAPPING_$abiEnvSuffix",
                    "SSOPTIMIZER_MAPPING_$shortUpper"
                ),
                localProperties = listOf(
                    "ssoptimizer.mapping.$abi",
                    "ssoptimizer.mapping.${target.shortId}",
                    "standalone.mapping.$abi",
                    "standalone.mapping.${target.shortId}"
                )
            )
            if (targetExplicit != null) {
                val file = LocalProperties.resolvePath(project.rootDir, targetExplicit)
                return ResolvedMapping(
                    file = file,
                    isSubset = sameCanonicalPath(project, file, subsetFile),
                    sourceDescription = "显式指定 (${file.absolutePath})"
                )
            }

            if (abi == primaryAbi) {
                val explicit = LocalProperties.resolve(
                    project = project,
                    gradleProperties = listOf("ssoptimizer.mapping", "standalone.mapping"),
                    envVariables = listOf("SSOPTIMIZER_MAPPING"),
                    localProperties = listOf("ssoptimizer.mapping", "standalone.mapping")
                )
                if (explicit != null) {
                    val file = LocalProperties.resolvePath(project.rootDir, explicit)
                    return ResolvedMapping(
                        file = file,
                        isSubset = sameCanonicalPath(project, file, subsetFile),
                        sourceDescription = "显式指定 (${file.absolutePath})"
                    )
                }
            }

            val candidates = privateCandidates(abi)
            val configuredPrivateDir = LocalProperties.resolve(
                project = project,
                gradleProperties = listOf("ssoptimizer.privateMappingDir"),
                envVariables = listOf("SSOPTIMIZER_PRIVATE_MAPPING_DIR"),
                localProperties = listOf("ssoptimizer.privateMappingDir")
            )
            if (configuredPrivateDir != null) {
                val dir = LocalProperties.resolvePath(project.rootDir, configuredPrivateDir)
                val found = findMappingInDir(dir, candidates)
                    ?: throw GradleException(
                        "已配置私有映射目录 ${dir.absolutePath}，但未找到适用于 ABI=$abi 的候选映射文件（已检查：${candidates.joinToString(", ")}）。"
                    )
                return ResolvedMapping(
                    file = found,
                    isSubset = false,
                    sourceDescription = "私有映射仓库 (${found.absolutePath})"
                )
            }

            val autoPrivateDir = File(project.rootDir, "../SSOptimizer-Mappings").normalize()
            if (autoPrivateDir.isDirectory) {
                val found = findMappingInDir(autoPrivateDir, candidates)
                if (found != null) {
                    return ResolvedMapping(
                        file = found,
                        isSubset = false,
                        sourceDescription = "自动探测私有映射仓库 (${found.absolutePath})"
                    )
                }
            }

            val localDevDir = File(project.rootDir, ".dev/mappings").normalize()
            if (localDevDir.isDirectory) {
                val found = findMappingInDir(localDevDir, candidates)
                if (found != null) {
                    return ResolvedMapping(
                        file = found,
                        isSubset = false,
                        sourceDescription = "本地 .dev 映射 (${found.absolutePath})"
                    )
                }
            }

            return ResolvedMapping(
                file = subsetFile,
                isSubset = true,
                sourceDescription = "公开仓库内置最小子集 (${subsetFile.absolutePath})"
            )
        }

        private fun findMappingInDir(dir: File, candidates: List<String>): File? {
            if (!dir.isDirectory) {
                return null
            }
            for (relative in candidates) {
                val candidate = File(dir, relative)
                if (candidate.isFile) {
                    return candidate
                }
            }
            return null
        }

        private fun sameCanonicalPath(project: Project, left: File, right: File): Boolean = try {
            left.canonicalFile == right.canonicalFile
        } catch (e: java.io.IOException) {
            project.logger.warn("无法解析映射文件规范路径，改用绝对路径比较（{} vs {}）：{}", left, right, e.message)
            left.absoluteFile.normalize() == right.absoluteFile.normalize()
        }

        private fun privateCandidates(abi: String): List<String> {
            val result = mutableListOf(
                "mappings/$abi.tiny.gz",
                "mappings/$abi.tiny",
                "$abi.tiny.gz",
                "$abi.tiny"
            )
            if (abi == "windows-rc8") {
                result.add("mappings-named.tiny")
                result.add("mappings/mappings-named.tiny")
            }
            return result
        }

        internal fun createRuntimeJarConfiguration(project: Project, name: String, transitive: Boolean): Configuration =
            project.configurations.create(name) {
                isCanBeConsumed = false
                isCanBeResolved = true
                isTransitive = transitive
                attributes {
                    attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
                    attribute(Category.CATEGORY_ATTRIBUTE, project.objects.named(Category::class.java, Category.LIBRARY))
                    attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, project.objects.named(LibraryElements::class.java, LibraryElements.JAR))
                    attribute(Bundling.BUNDLING_ATTRIBUTE, project.objects.named(Bundling::class.java, Bundling.EXTERNAL))
                }
            }

        private fun runJavaTool(
            javaBin: String,
            jvmArgs: List<String>,
            classpath: Collection<File>,
            mainClass: String,
            args: List<String>,
            errorPrefix: String
        ): String {
            val command = buildList {
                add(javaBin)
                addAll(jvmArgs)
                add("-cp")
                add(classpath.joinToString(File.pathSeparator) { it.absolutePath })
                add(mainClass)
                addAll(args)
            }
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val outputText = process.inputStream.bufferedReader().use { it.readText() }
            val exitCode = process.waitFor()
            if (exitCode != 0) {
                throw GradleException("$errorPrefix (exit=$exitCode)：\n$outputText")
            }
            return outputText
        }

        internal fun openMaybeGzipped(path: Path): InputStream {
            val raw = BufferedInputStream(Files.newInputStream(path))
            raw.mark(2)
            val gzipped = raw.read() == 0x1f && raw.read() == 0x8b
            raw.reset()
            return if (gzipped) GZIPInputStream(raw) else raw
        }

        internal fun readObfToNamedTiny(path: Path): MemoryMappingTree {
            val tree = MemoryMappingTree()
            openMaybeGzipped(path).use { stream ->
                InputStreamReader(stream, StandardCharsets.UTF_8).use { reader ->
                    MappingReader.read(reader, tree)
                }
            }
            if (tree.srcNamespace != "obf" || !tree.dstNamespaces.contains("named")) {
                throw GradleException("映射文件命名空间不符合预期（需要 obf -> named）：$path")
            }
            return tree
        }

        /**
         * 若映射文件为 gzip 压缩格式则解压到目标临时文件，否则直接返回原文件。
         */
        fun ensureUncompressedTiny(source: File, targetFile: File): File {
            if (!isGzipped(source)) {
                return source
            }
            targetFile.parentFile?.mkdirs()
            openMaybeGzipped(source.toPath()).use { input ->
                FileOutputStream(targetFile).use { out ->
                    input.copyTo(out)
                }
            }
            return targetFile
        }

        fun isGzipped(file: File): Boolean {
            Files.newInputStream(file.toPath()).use { stream ->
                return stream.read() == 0x1f && stream.read() == 0x8b
            }
        }

    }

}
