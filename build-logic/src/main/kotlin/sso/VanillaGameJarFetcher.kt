package sso

import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import java.io.File
import java.util.Locale

internal object VanillaGameJarFetcher {

    fun ensureAvailable(
        targetAbi: String,
        installerFileName: String,
        installerUrl: String,
        expectedSha256: Map<String, String>,
        outputDir: File,
        downloadMirror: String,
        offlineMode: Boolean,
        logger: Logger
    ) {
        if (NsisRemoteExtractor.isCacheComplete(outputDir, expectedSha256)) {
            return
        }
        if (offlineMode) {
            throw GradleException(
                "当前处于 Gradle --offline 模式，且本地缓存目录缺少完整的 Starsector 核心 JAR：${outputDir.absolutePath}。\n" +
                    "请联网构建一次以填充缓存，或通过 -Pssoptimizer.obfGameDir=<目录> 指定本地目录。"
            )
        }

        val mirror = downloadMirror.lowercase(Locale.ROOT)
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
                        "official" -> installerUrl

                        "fossic" -> FossicMirrorResolver.resolveGameInstallerUrl(
                            client,
                            installerFileName
                        ) ?: throw GradleException("FOSSIC API 未找到原版安装包：$installerFileName")

                        else -> error("unreachable")
                    }
                    NsisRemoteExtractor.fetchAndExtractCoreJars(client, url, expectedSha256, outputDir, false, logger)
                    return
                } catch (e: Exception) {
                    failures.add("[$source] ${e.message}")
                    if (source != order.last()) {
                        logger.warn("从 $source 获取 Starsector 核心 JAR 失败（${e.message}），尝试下一源...")
                    }
                }
            }
        }
        throw GradleException("无法获取 Starsector ($targetAbi) 核心 JAR：\n  - " + failures.joinToString("\n  - "))
    }

}
