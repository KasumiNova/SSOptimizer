package sso

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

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
        VanillaGameJarFetcher.ensureAvailable(
            targetAbi = targetAbi.get(),
            installerFileName = installerFileName.get(),
            installerUrl = installerUrl.get(),
            expectedSha256 = coreJarSha256.get(),
            outputDir = outputDir.get().asFile,
            downloadMirror = downloadMirror.getOrElse("auto"),
            offlineMode = offlineMode.getOrElse(false),
            logger = logger
        )
    }

}
