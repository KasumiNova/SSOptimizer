package sso

import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * 提取编译期所需的 Graphics.jar 到共享缓存目录，支持 Bitbucket 官方 7z 与 FOSSIC 镜像 ZIP (HTTP Range)，
 * 并强制校验 SHA-256。
 */
abstract class FetchGraphicsLibJarTask : DefaultTask() {

    @get:Input
    abstract val modId: Property<String>

    @get:Input
    abstract val modVersion: Property<String>

    @get:Input
    abstract val archiveUrl: Property<String>

    @get:Input
    abstract val archiveSha256: Property<String>

    @get:Input
    abstract val jarEntryPath: Property<String>

    @get:Input
    abstract val jarSha256: Property<String>

    @get:Input
    abstract val fossicJarSha256: Property<String>

    @get:Internal
    abstract val downloadMirror: Property<String>

    @get:Internal
    abstract val offlineMode: Property<Boolean>

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    init {
        outputs.upToDateWhen {
            val file = outputJar.orNull?.asFile ?: return@upToDateWhen false
            if (!file.isFile) return@upToDateWhen false
            val allowed = allowedJarHashes()
            allowed.isNotEmpty() && NsisRemoteExtractor.sha256Hex(file).lowercase(Locale.ROOT) in allowed
        }
    }

    private fun allowedJarHashes(): Set<String> = listOfNotNull(
        jarSha256.orNull?.lowercase(Locale.ROOT),
        fossicJarSha256.orNull?.lowercase(Locale.ROOT)
    ).filter { it.isNotBlank() }.toSet()

    @TaskAction
    fun fetch() {
        val targetFile = outputJar.get().asFile
        val allowed = allowedJarHashes()
        if (targetFile.isFile && NsisRemoteExtractor.sha256Hex(targetFile).lowercase(Locale.ROOT) in allowed) {
            return
        }
        if (offlineMode.getOrElse(false)) {
            throw GradleException(
                "当前处于 Gradle --offline 模式，且本地缓存缺少 Graphics.jar：${targetFile.absolutePath}。\n" +
                    "请联网构建一次以填充缓存，或通过 -Pssoptimizer.graphicsLibJar=<path> 显式指定。"
            )
        }

        val mirror = downloadMirror.getOrElse("auto").lowercase(Locale.ROOT)
        val order = when (mirror) {
            "official" -> listOf("official")
            "fossic" -> listOf("fossic", "official")
            "auto" -> listOf("official", "fossic")
            else -> throw GradleException("未知的下载镜像策略 ssoptimizer.downloadMirror=$mirror（可选：auto / official / fossic）")
        }

        val parentDir = targetFile.parentFile
        NsisRemoteExtractor.withDirectoryLock(parentDir) {
            if (targetFile.isFile && NsisRemoteExtractor.sha256Hex(targetFile).lowercase(Locale.ROOT) in allowed) {
                return@withDirectoryLock
            }
            val failures = mutableListOf<String>()
            NsisRemoteExtractor.newHttpClient().use { client ->
                for (source in order) {
                    try {
                        when (source) {
                            "official" -> fetchFromOfficial7z(client, targetFile)
                            "fossic" -> fetchFromFossicZip(client, targetFile)
                        }
                        return@withDirectoryLock
                    } catch (e: Exception) {
                        failures.add("[$source] ${e.message}")
                        if (source != order.last()) {
                            logger.warn("从 $source 获取 Graphics.jar 失败（${e.message}），尝试下一源...")
                        }
                    }
                }
            }
            throw GradleException("无法获取 Graphics.jar：\n  - " + failures.joinToString("\n  - "))
        }
    }

    private fun fetchFromFossicZip(client: java.net.http.HttpClient, targetFile: java.io.File) {
        val zipUrl = FossicMirrorResolver.resolveModZipUrl(client, modId.get(), modVersion.get())
            ?: throw GradleException("FOSSIC API 未找到 ${modId.get()} ${modVersion.get()} 的 ZIP 下载地址")
        logger.lifecycle("正在从 FOSSIC 镜像按需提取 ${jarEntryPath.get()}：$zipUrl")
        val jarBytes = NsisRemoteExtractor.extractZipEntryViaRange(client, zipUrl, jarEntryPath.get())
        val expectedHash = fossicJarSha256.get()
        val actualHash = NsisRemoteExtractor.sha256Hex(jarBytes)
        if (!actualHash.equals(expectedHash, ignoreCase = true)) {
            throw GradleException(
                "FOSSIC 镜像 Graphics.jar SHA-256 校验失败：\n  期望: $expectedHash\n  实际: $actualHash\n  来源: $zipUrl"
            )
        }
        targetFile.parentFile?.mkdirs()
        val tempFile = Files.createTempFile(targetFile.parentFile.toPath(), ".graphicslib-", ".jar")
        try {
            Files.write(tempFile, jarBytes)
            Files.move(tempFile, targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            logger.lifecycle("✓ 已从 FOSSIC 镜像缓存 Graphics.jar -> ${targetFile.absolutePath}")
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    private fun fetchFromOfficial7z(client: java.net.http.HttpClient, targetFile: java.io.File) {
        targetFile.parentFile?.mkdirs()
        val tempDir = Files.createTempDirectory(targetFile.parentFile.toPath(), ".graphicslib-")
        try {
            val archivePath = tempDir.resolve("GraphicsLib.7z")
            val url = archiveUrl.get()
            logger.lifecycle("正在下载 GraphicsLib 官方编译依赖归档：$url")
            NsisRemoteExtractor.downloadFile(client, url, archivePath)

            val expectedArchiveHash = archiveSha256.get()
            val actualArchiveHash = NsisRemoteExtractor.sha256Hex(archivePath.toFile())
            if (!actualArchiveHash.equals(expectedArchiveHash, ignoreCase = true)) {
                throw GradleException(
                    "GraphicsLib 归档 SHA-256 校验失败：\n  期望: $expectedArchiveHash\n  实际: $actualArchiveHash\n  来源: $url"
                )
            }

            val expectedEntry = jarEntryPath.get().replace('\\', '/')
            val extractedJar = tempDir.resolve("Graphics.jar")
            var found = false
            SevenZFile.builder().setPath(archivePath).get().use { sevenZ ->
                var entry = sevenZ.nextEntry
                while (entry != null) {
                    val normalized = entry.name.replace('\\', '/')
                    if (!entry.isDirectory && normalized == expectedEntry) {
                        Files.newOutputStream(extractedJar).use { out ->
                            val buf = ByteArray(16384)
                            while (true) {
                                val read = sevenZ.read(buf)
                                if (read < 0) break
                                out.write(buf, 0, read)
                            }
                        }
                        found = true
                        break
                    }
                    entry = sevenZ.nextEntry
                }
            }
            if (!found) {
                throw GradleException("GraphicsLib 归档中未找到条目 $expectedEntry：$url")
            }

            val expectedJarHash = jarSha256.get()
            val actualJarHash = NsisRemoteExtractor.sha256Hex(extractedJar.toFile())
            if (!actualJarHash.equals(expectedJarHash, ignoreCase = true)) {
                throw GradleException(
                    "提取的 Graphics.jar SHA-256 校验失败：\n  期望: $expectedJarHash\n  实际: $actualJarHash"
                )
            }

            Files.move(extractedJar, targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            logger.lifecycle("✓ 已缓存 Graphics.jar -> ${targetFile.absolutePath}")
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

}
