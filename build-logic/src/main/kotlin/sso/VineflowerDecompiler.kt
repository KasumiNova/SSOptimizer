package sso

import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import org.jetbrains.java.decompiler.main.decompiler.ConsoleDecompiler
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale

internal object VineflowerDecompiler {
    const val OPTIONS_VERSION = "2"

    private val lowerHex: HexFormat = HexFormat.of()

    /**
     * 按依赖层级确定反编译某核心 JAR 时应传入的其余核心 JAR，
     * 避免底层基础包未变化时被上层 starfarer_obf 映射变更连带失效。
     */
    private val CORE_EXTERNAL_DEPS: Map<String, List<String>> = mapOf(
        "starfarer.api.jar" to emptyList(),
        "fs.common_obf.jar" to listOf("starfarer.api.jar"),
        "fs.sound_obf.jar" to listOf("fs.common_obf.jar", "starfarer.api.jar"),
        "starfarer_obf.jar" to listOf("starfarer.api.jar", "fs.common_obf.jar", "fs.sound_obf.jar")
    )

    fun defaultClasspath(): List<File> {
        val location = ConsoleDecompiler::class.java.protectionDomain?.codeSource?.location
            ?: throw GradleException("无法定位内置 Vineflower JAR 路径")
        val jarFile = File(location.toURI())
        if (!jarFile.isFile) {
            throw GradleException("内置 Vineflower JAR 不存在：${jarFile.absolutePath}")
        }
        return listOf(jarFile)
    }

    fun decompileCoreJars(
        namedCoreJarsByName: Map<String, File>,
        externalLibraryJars: Collection<File>,
        sourcesCacheDir: File,
        vineflowerVersion: String,
        logger: Logger,
        decompilerClasspath: Collection<File> = defaultClasspath()
    ): Map<String, File> {
        val cpFiles = decompilerClasspath.filter { it.isFile }
        if (cpFiles.isEmpty()) {
            throw GradleException("Vineflower 反编译器类路径为空")
        }
        val cpString = cpFiles.joinToString(File.pathSeparator) { it.absolutePath }
        val libFiles = externalLibraryJars.filter { it.isFile }.distinctBy { it.canonicalPath }.sortedBy { it.name }

        val jarHashes = LinkedHashMap<String, String>(namedCoreJarsByName.size)
        for ((name, file) in namedCoreJarsByName) {
            if (!file.isFile) {
                throw GradleException("待反编译的 named 游戏 JAR 不存在：${file.absolutePath}")
            }
            jarHashes[name] = WorkspaceFiles.sha256Hex(file)
        }

        val result = LinkedHashMap<String, File>(namedCoreJarsByName.size)
        for (jarName in GameWorkspaceLayout.CORE_JAR_NAMES) {
            val targetJar = namedCoreJarsByName[jarName] ?: continue
            val artifactId = GameWorkspaceLayout.coreArtifactId(jarName)
            val coreDepNames = CORE_EXTERNAL_DEPS[jarName].orEmpty()
            val externalCoreJars = coreDepNames.mapNotNull { namedCoreJarsByName[it] }
            val depHashes = coreDepNames.mapNotNull { dep -> jarHashes[dep]?.let { dep to it } }
            val cacheKey = computeEntryCacheKey(
                jarName = jarName,
                jarSha256 = jarHashes.getValue(jarName),
                depCoreHashes = depHashes,
                vineflowerVersion = vineflowerVersion,
                optionsVersion = OPTIONS_VERSION
            )

            val cachedFile = decompileSingleCached(
                jarFile = targetJar,
                artifactId = artifactId,
                cacheKey = cacheKey,
                externalJars = externalCoreJars + libFiles,
                sourcesCacheDir = sourcesCacheDir,
                classpath = cpString,
                logger = logger
            )
            result[jarName] = cachedFile
        }
        return result
    }

    internal fun computeEntryCacheKey(
        jarName: String,
        jarSha256: String,
        depCoreHashes: List<Pair<String, String>>,
        vineflowerVersion: String,
        optionsVersion: String
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun feed(part: String) {
            digest.update(part.toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
        }
        feed("jar:$jarName=$jarSha256")
        for ((depName, depHash) in depCoreHashes.sortedBy { it.first }) {
            feed("dep:$depName=$depHash")
        }
        feed("vf:$vineflowerVersion")
        feed("opts:$optionsVersion")
        return lowerHex.formatHex(digest.digest()).substring(0, 16)
    }

    private fun decompileSingleCached(
        jarFile: File,
        artifactId: String,
        cacheKey: String,
        externalJars: List<File>,
        sourcesCacheDir: File,
        classpath: String,
        logger: Logger
    ): File {
        val artifactDir = File(sourcesCacheDir, artifactId)
        val cachedJar = File(artifactDir, "$cacheKey-sources.jar")
        if (cachedJar.isFile && cachedJar.length() > 0L) {
            return cachedJar
        }

        val lockFile = File(File(sourcesCacheDir, ".locks"), "$artifactId-$cacheKey.lock").toPath()
        return WorkspaceFiles.withFileLock(lockFile) {
            if (cachedJar.isFile && cachedJar.length() > 0L) {
                return@withFileLock cachedJar
            }
            artifactDir.mkdirs()
            val tempFile = Files.createTempFile(artifactDir.toPath(), ".vf-$cacheKey-", ".jar").toFile()
            try {
                runVineflower(jarFile, tempFile, externalJars, classpath, logger)
                if (!tempFile.isFile || tempFile.length() <= 0L) {
                    throw GradleException("Vineflower 未生成有效的源码归档：${jarFile.name}")
                }
                WorkspaceFiles.moveAtomically(tempFile.toPath(), cachedJar.toPath())
            } catch (e: Throwable) {
                tempFile.delete()
                throw e
            }
            cachedJar
        }
    }

    private fun runVineflower(
        inputJar: File,
        outputJar: File,
        externalJars: List<File>,
        classpath: String,
        logger: Logger
    ) {
        val javaBin = File(
            System.getProperty("java.home"),
            if (System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("win")) "bin/java.exe" else "bin/java"
        ).absolutePath
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 16)

        val command = buildList {
            add(javaBin)
            add("-Xmx4g")
            add("-cp")
            add(classpath)
            add(ConsoleDecompiler::class.java.name)
            add("--file")
            add("--decompile-generics=true")
            add("--remove-synthetic=true")
            add("--remove-bridge=true")
            add("--keep-literals=true")
            add("--variable-renaming=jad")
            add("--rename-parameters=true")
            add("--preferred-line-length=120")
            add("--indent-string=    ")
            add("--include-runtime=current")
            add("--log-level=warn")
            add("--skip-extra-files=true")
            add("--thread-count=$threads")
            for (ext in externalJars) {
                add("-e=${ext.absolutePath}")
            }
            add(inputJar.absolutePath)
            add(outputJar.absolutePath)
        }

        logger.lifecycle("▶ 正在使用 Vineflower 反编译 ${inputJar.name} (threads=$threads) ...")
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val logText = process.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        val exitCode = process.waitFor()
        if (exitCode != 0) {
            throw GradleException("Vineflower 反编译 ${inputJar.name} 失败 (exit=$exitCode)：\n$logText")
        }
        logger.lifecycle("✓ 反编译完成：${inputJar.name}")
    }
}
