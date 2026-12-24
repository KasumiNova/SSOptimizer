package sso

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.util.Locale

/**
 * 按需从官方公开 Windows NSIS 安装包（或 FOSSIC 镜像）提取 starsector-core 目录下的 JAR 到本地共享缓存，
 * 并在缓存完整且 SHA-256 一致时直接跳过网络请求。
 */
abstract class FetchVanillaGameJarsTask : DefaultTask() {
    @get:Input
    abstract val targetAbi: Property<String>

    @get:Input
    abstract val installerFileName: Property<String>

    @get:Input
    abstract val installerUrl: Property<String>

    @get:Input
    abstract val coreJarSha256: MapProperty<String, String>

    @get:Internal
    abstract val downloadMirror: Property<String>

    @get:Internal
    abstract val offlineMode: Property<Boolean>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    init {
        outputs.upToDateWhen {
            val dir = outputDir.orNull?.asFile ?: return@upToDateWhen false
            val expected = coreJarSha256.orNull ?: return@upToDateWhen false
            expected.isNotEmpty() && NsisRemoteExtractor.isCacheComplete(dir, expected)
        }
    }

    @TaskAction
    fun fetch() {
        val dir = outputDir.get().asFile
        val expected = coreJarSha256.get()
        if (NsisRemoteExtractor.isCacheComplete(dir, expected)) {
            return
        }
        val offline = offlineMode.getOrElse(false)
        if (offline) {
            throw GradleException(
                "当前处于 Gradle --offline 模式，且本地缓存目录缺少完整的 Starsector 核心 JAR：${dir.absolutePath}。\n" +
                    "请联网构建一次以填充缓存，或通过 -Pssoptimizer.obfGameDir=<目录> 指定本地目录。"
            )
        }

        val mirror = downloadMirror.getOrElse("auto").lowercase(Locale.ROOT)
        val order = when (mirror) {
            "official" -> listOf("official")
            "fossic" -> listOf("fossic", "official")
            "auto" -> listOf("official", "fossic")
            else -> throw GradleException("未知的下载镜像策略 ssoptimizer.downloadMirror=$mirror（可选：auto / official / fossic）")
        }

        val failures = mutableListOf<String>()
        NsisRemoteExtractor.newHttpClient().use { client ->
            for (source in order) {
                try {
                    val url = when (source) {
                        "official" -> installerUrl.get()
                        "fossic" -> FossicMirrorResolver.resolveGameInstallerUrl(
                            client,
                            installerFileName.get()
                        ) ?: throw GradleException("FOSSIC API 未找到原版安装包：${installerFileName.get()}")
                        else -> error("unreachable")
                    }
                    NsisRemoteExtractor.fetchAndExtractCoreJars(client, url, expected, dir, false, logger)
                    return
                } catch (e: Exception) {
                    val msg = "[$source] ${e.message}"
                    failures.add(msg)
                    if (source != order.last()) {
                        logger.warn("从 $source 获取 Starsector 核心 JAR 失败（${e.message}），尝试下一源...")
                    }
                }
            }
        }
        throw GradleException("无法获取 Starsector (${targetAbi.get()}) 核心 JAR：\n  - " + failures.joinToString("\n  - "))
    }
}
