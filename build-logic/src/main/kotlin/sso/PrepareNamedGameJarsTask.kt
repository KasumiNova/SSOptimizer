package sso

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * 将本地原版 Starsector 核心 JAR 从 obf 重映射为 named 并清洗非法 JVM 标识符，
 * 对主目标同步在本地 Maven 缓存中产出对应的 sources JAR 以便 IDE 索引源码。
 */
abstract class PrepareNamedGameJarsTask : DefaultTask() {

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mappingFile: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val obfCoreJars: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val libraryJars: ConfigurableFileCollection

    @get:Input
    abstract val targetAbi: Property<String>

    @get:Input
    abstract val sanitizerVersion: Property<String>

    @get:Input
    abstract val generateSources: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val namedMavenVersion: Property<String>

    @get:Input
    @get:Optional
    abstract val vineflowerVersion: Property<String>

    @get:Input
    abstract val decompilerOptionsVersion: Property<String>

    @get:Internal
    abstract val downloadMirror: Property<String>

    @get:Internal
    abstract val offlineMode: Property<Boolean>

    @get:Internal
    abstract val coreDir: DirectoryProperty

    @get:Internal
    abstract val mavenRepoDir: DirectoryProperty

    @get:Internal
    abstract val sourcesCacheDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:OutputDirectory
    @get:Optional
    abstract val sourcesOutputDir: DirectoryProperty

    @TaskAction
    fun prepare() {
        val outDirFile = outputDir.get().asFile
        val mavenDir = mavenRepoDir.orNull?.asFile
        val version = namedMavenVersion.orNull
        if (mavenDir != null && version != null) {
            val withSources = generateSources.getOrElse(false)
            val resolvedCoreDir = coreDir.orNull?.asFile
                ?: obfCoreJars.files.firstOrNull { it.isFile }?.parentFile
            val spec = NamedMavenMaterializationSpec(
                abi = targetAbi.get(),
                version = version,
                withSources = withSources,
                vineflowerVersion = vineflowerVersion.getOrElse(""),
                mappingFile = mappingFile.orNull?.asFile,
                coreDir = resolvedCoreDir,
                officialDist = null,
                downloadMirror = downloadMirror.getOrElse("auto"),
                offlineMode = offlineMode.getOrElse(false),
                mavenRepoDir = mavenDir,
                sourcesCacheDir = sourcesCacheDir.get().asFile
            )
            NamedGameMavenCache.ensureMaterialized(spec, logger)
            NamedGameMavenCache.syncFromMaven(
                mavenRepoDir = mavenDir,
                version = version,
                withSources = withSources,
                namedOutputDir = outDirFile,
                sourcesOutputDir = sourcesOutputDir.orNull?.asFile
            )
            return
        }

        NamedGameRemapper.remapCoreJars(
            mappingFile = mappingFile.orNull?.asFile,
            obfCoreJars = obfCoreJars.files,
            libraryJars = libraryJars.files,
            outputDir = outDirFile,
            logger = logger
        )
    }

}
