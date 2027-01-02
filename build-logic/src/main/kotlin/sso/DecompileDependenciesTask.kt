package sso

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * 使用 Vineflower 将 named 核心游戏 JAR 反编译到 dev-resources/sources/，
 * 复用共享单 JAR 反编译缓存，避免与 deobf 自动产出源码重复计算。
 */
abstract class DecompileDependenciesTask : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val namedGameJars: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val externalLibraryJars: ConfigurableFileCollection

    @get:Input
    abstract val vineflowerVersion: Property<String>

    @get:Input
    abstract val decompilerOptionsVersion: Property<String>

    @get:Internal
    abstract val sourcesCacheDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun decompile() {
        val namedByName = namedGameJars.files
            .filter { it.isFile }
            .associateBy { it.name }
        if (namedByName.isEmpty()) {
            throw GradleException("未找到任何 named 游戏 JAR，请先确认本地游戏目录或映射配置正确。")
        }

        val sourcesByName = VineflowerDecompiler.decompileCoreJars(
            namedCoreJarsByName = namedByName,
            externalLibraryJars = externalLibraryJars.files,
            sourcesCacheDir = sourcesCacheDir.get().asFile,
            vineflowerVersion = vineflowerVersion.get(),
            logger = logger
        )

        val outDir = outputDir.get().asFile
        outDir.mkdirs()
        for ((jarName, cachedSources) in sourcesByName) {
            val baseName = jarName.removeSuffix(".jar")
            val targetSourcesJar = File(outDir, "$baseName-sources.jar")
            WorkspaceFiles.linkOrCopyAtomically(cachedSources.toPath(), targetSourcesJar.toPath())
        }
        logger.lifecycle("✓ 已同步 ${sourcesByName.size} 个源码归档 -> ${outDir.absolutePath}")
    }

}
