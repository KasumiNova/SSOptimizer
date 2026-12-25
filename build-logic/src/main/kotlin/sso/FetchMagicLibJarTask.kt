package sso

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.net.http.HttpClient
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * 提取编译期所需的 MagicLib.jar 到共享缓存目录，支持官方 GitHub ZIP 与 FOSSIC 镜像 ZIP 的 HTTP Range 提取，
 * 并在写入缓存前强制校验 SHA-256。
 */
abstract class FetchMagicLibJarTask : DefaultTask() {
    @get:Input
    abstract val modId: Property<String>

    @get:Input
    abstract val modVersion: Property<String>

    @get:Input
    abstract val archiveUrl: Property<String>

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
                "当前处于 Gradle --offline 模式，且本地缓存缺少 MagicLib.jar：${targetFile.absolutePath}。\n" +
                    "请联网构建一次以填充缓存，或通过 -Pssoptimizer.magicLibJar=<path> 显式指定。"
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
                            "official" -> fetchFromZip(client, targetFile, archiveUrl.get(), jarSha256.get(), "官方源")
                            "fossic" -> {
                                val zipUrl = FossicMirrorResolver.resolveModZipUrl(client, modId.get(), modVersion.get())
                                    ?: throw GradleException("FOSSIC API 未找到 ${modId.get()} ${modVersion.get()} 的 ZIP 下载地址")
                                fetchFromZip(client, targetFile, zipUrl, fossicJarSha256.get(), "FOSSIC 镜像")
                            }
                        }
                        return@withDirectoryLock
                    } catch (e: Exception) {
                        failures.add("[$source] ${e.message}")
                        if (source != order.last()) {
                            logger.warn("从 $source 获取 MagicLib.jar 失败（${e.message}），尝试下一源...")
                        }
                    }
                }
            }
            throw GradleException("无法获取 MagicLib.jar：\n  - " + failures.joinToString("\n  - "))
        }
    }

    private fun fetchFromZip(
        client: HttpClient,
        targetFile: File,
        zipUrl: String,
        expectedHash: String,
        sourceLabel: String
    ) {
        logger.lifecycle("正在从$sourceLabel 按需提取 ${jarEntryPath.get()}：$zipUrl")
        val jarBytes = NsisRemoteExtractor.extractZipEntryViaRange(client, zipUrl, jarEntryPath.get())
        val actualHash = NsisRemoteExtractor.sha256Hex(jarBytes)
        if (!actualHash.equals(expectedHash, ignoreCase = true)) {
            throw GradleException(
                "${sourceLabel} MagicLib.jar SHA-256 校验失败：\n  期望: $expectedHash\n  实际: $actualHash\n  来源: $zipUrl"
            )
        }
        targetFile.parentFile?.mkdirs()
        val tempFile = Files.createTempFile(targetFile.parentFile.toPath(), ".magiclib-", ".jar")
        try {
            Files.write(tempFile, jarBytes)
            try {
                Files.move(tempFile, targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(tempFile, targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            logger.lifecycle("✓ 已从$sourceLabel 缓存 MagicLib.jar -> ${targetFile.absolutePath}")
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }
}
