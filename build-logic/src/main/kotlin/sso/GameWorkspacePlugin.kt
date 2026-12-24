package sso

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import java.io.File
import java.util.Locale

/**
 * 解析本地原版 Starsector 游戏目录，注册离线 LWJGL3+LWJGLY 预合并任务与增量反混淆任务 prepareNamedGameJars。
 */
class GameWorkspacePlugin : Plugin<Project> {
    private data class TargetWorkspace(
        val installDir: Provider<File>,
        val coreDir: Provider<File>,
        val libraryFilesProvider: Provider<List<File>>,
        val prepareTask: TaskProvider<PrepareNamedGameJarsTask>,
        val obfCoreJars: FileCollection,
        val namedCoreJars: FileCollection,
        val gameLibraryJars: FileCollection,
        val xstreamLibraryFiles: FileCollection,
        val exported: Map<String, Any>
    )

    override fun apply(project: Project) {
        project.pluginManager.apply(MappingPlugin::class.java)
        val mappingExt = project.extensions.getByType(MappingExtension::class.java)
        val ext = project.extensions.create("ssoGameWorkspace", GameWorkspaceExtension::class.java, project)

        project.repositories.maven {
            url = project.uri("https://maven.cleanroommc.com/")
            content {
                includeGroup("com.cleanroommc")
            }
        }

        val libs = project.extensions.getByType(VersionCatalogsExtension::class.java).named("libs")
        val lwjgl3Version = libs.findVersion("lwjgl3").get().requiredVersion
        val hostOs = System.getProperty("os.name", "").lowercase(Locale.ROOT)
        val nativeClassifier = if (hostOs.contains("win")) "natives-windows" else "natives-linux"

        val xstreamConfig = MappingPlugin.createRuntimeJarConfiguration(project, "ssoWorkspaceXstream", transitive = false)
        project.dependencies.add(xstreamConfig.name, libs.findLibrary("xstream").get())

        val lwjgl3Config = MappingPlugin.createRuntimeJarConfiguration(project, "ssoWorkspaceLwjgl3", transitive = false)
        for (alias in listOf("lwjgl3-core", "lwjgl3-opengl", "lwjgl3-openal", "lwjgl3-sdl")) {
            project.dependencies.add(lwjgl3Config.name, libs.findLibrary(alias).get())
        }

        val lwjglyConfig = MappingPlugin.createRuntimeJarConfiguration(project, "ssoWorkspaceLwjgly", transitive = false)
        project.dependencies.add(lwjglyConfig.name, libs.findLibrary("lwjgly").get())
        project.dependencies.add(lwjglyConfig.name, libs.findLibrary("lwjgly-spi").get())

        val lwjglyToolConfig = MappingPlugin.createRuntimeJarConfiguration(project, "ssoWorkspaceLwjglyTool", transitive = false)
        for (alias in listOf("lwjgly", "lwjgly-spi", "asm", "asm-tree", "asm-commons")) {
            project.dependencies.add(lwjglyToolConfig.name, libs.findLibrary(alias).get())
        }

        val lwjglNativesConfig = MappingPlugin.createRuntimeJarConfiguration(project, "ssoWorkspaceLwjglNatives", transitive = false)
        for (artifact in LWJGL3_ARTIFACTS) {
            project.dependencies.add(
                lwjglNativesConfig.name,
                "org.lwjgl:$artifact:$lwjgl3Version:$nativeClassifier@jar"
            )
        }

        val prepareLwjglyTask = project.tasks.register("prepareLwjglyCompileJar", PrepareLwjglyCompileJarTask::class.java) {
            group = "game workspace"
            description = "离线合并 LWJGL 3 与 LWJGLY 兼容层为单一编译与测试期 JAR"
            lwjgl3Jars.from(lwjgl3Config)
            lwjglyJars.from(lwjglyConfig)
            transformerClasspath.from(lwjglyToolConfig)
            mergerVersion.set("1")
            outputJar.set(project.layout.buildDirectory.file("game-workspace/lwjgly/lwjgl3-lwjgly-merged.jar"))
        }
        val lwjglyCompileJar = project.files(prepareLwjglyTask.flatMap { it.outputJar })
        val lwjglNativeFiles = project.files(lwjglNativesConfig)
        val lwjglRuntimeFiles = project.files(lwjglyCompileJar, lwjglNativeFiles)

        val primaryAbi = mappingExt.gameAbi.get()
        val selectedTargets = GameTargets.resolveSelected(project, primaryAbi)
        val primaryTarget = selectedTargets.firstOrNull { it.abi == primaryAbi }
            ?: GameTargets.find(primaryAbi)
            ?: GameTarget(abi = primaryAbi, version = primaryAbi, shortId = primaryAbi.replace("-", ""))

        val primary = registerTargetWorkspace(
            project = project,
            target = primaryTarget,
            isPrimary = true,
            primaryAbi = primaryAbi,
            mappingFileProvider = mappingExt.mappingFile,
            isSubsetProvider = mappingExt.isSubset,
            mappingSourceProvider = mappingExt.sourceDescription,
            outputSubDir = mappingExt.gameAbi.map { abi -> "game-workspace/$abi/named" },
            fallbackLibraries = null,
            xstreamConfig = xstreamConfig,
            lwjglyCompileJar = lwjglyCompileJar
        )

        ext.prepareTask = primary.prepareTask
        ext.prepareLwjglyTask = prepareLwjglyTask
        ext.gameDir = primary.installDir
        ext.obfCoreDir = primary.coreDir
        ext.obfCoreJars = primary.obfCoreJars
        ext.namedCoreJars = primary.namedCoreJars
        ext.gameLibraryJars = primary.gameLibraryJars
        ext.xstreamLibraryFiles = primary.xstreamLibraryFiles
        ext.lwjglyCompileJar = lwjglyCompileJar
        ext.lwjglNativeFiles = lwjglNativeFiles
        ext.lwjglLibraryFiles = lwjglyCompileJar
        ext.lwjglRuntimeFiles = lwjglRuntimeFiles

        // 导出纯 Gradle API 类型属性，便于 apply(from = ...) 独立脚本安全消费。
        project.extensions.extraProperties["ssoGameWorkspace.prepareTask"] = primary.prepareTask
        project.extensions.extraProperties["ssoGameWorkspace.prepareLwjglyTask"] = prepareLwjglyTask
        project.extensions.extraProperties["ssoGameWorkspace.gameDir"] = ext.gameDir
        project.extensions.extraProperties["ssoGameWorkspace.obfCoreJars"] = ext.obfCoreJars
        project.extensions.extraProperties["ssoGameWorkspace.namedCoreJars"] = ext.namedCoreJars
        project.extensions.extraProperties["ssoGameWorkspace.gameLibraryJars"] = ext.gameLibraryJars
        project.extensions.extraProperties["ssoGameWorkspace.xstreamLibraryFiles"] = ext.xstreamLibraryFiles
        project.extensions.extraProperties["ssoGameWorkspace.lwjglyCompileJar"] = ext.lwjglyCompileJar
        project.extensions.extraProperties["ssoGameWorkspace.lwjglNativeFiles"] = ext.lwjglNativeFiles
        project.extensions.extraProperties["ssoGameWorkspace.lwjglLibraryFiles"] = ext.lwjglLibraryFiles
        project.extensions.extraProperties["ssoGameWorkspace.lwjglRuntimeFiles"] = ext.lwjglRuntimeFiles

        val exportedTargets = selectedTargets.map { target ->
            if (target.abi == primaryAbi) {
                primary.exported
            } else {
                val resolvedMapping = project.providers.provider {
                    MappingPlugin.resolveMappingForTarget(project, target, primaryAbi)
                }
                registerTargetWorkspace(
                    project = project,
                    target = target,
                    isPrimary = false,
                    primaryAbi = primaryAbi,
                    mappingFileProvider = resolvedMapping.map { it.file },
                    isSubsetProvider = resolvedMapping.map { it.isSubset },
                    mappingSourceProvider = resolvedMapping.map { it.sourceDescription },
                    outputSubDir = project.providers.provider { "game-workspace/${target.abi}/named" },
                    fallbackLibraries = primary.libraryFilesProvider,
                    xstreamConfig = xstreamConfig,
                    lwjglyCompileJar = lwjglyCompileJar
                ).exported
            }
        }
        project.extensions.extraProperties["ssoTargets"] = exportedTargets
        project.extensions.extraProperties["ssoGameWorkspace.detectCoreJarVersion"] =
            java.util.function.Function<File, String> { file -> GameTargets.detectCoreJarVersion(file) }
    }

    private fun registerTargetWorkspace(
        project: Project,
        target: GameTarget,
        isPrimary: Boolean,
        primaryAbi: String,
        mappingFileProvider: Provider<File>,
        isSubsetProvider: Provider<Boolean>,
        mappingSourceProvider: Provider<String>,
        outputSubDir: Provider<String>,
        fallbackLibraries: Provider<List<File>>?,
        xstreamConfig: Configuration,
        lwjglyCompileJar: FileCollection
    ): TargetWorkspace {
        val abi = target.abi
        val shortId = target.shortId
        val shortUpper = shortId.uppercase(Locale.ROOT)
        val abiEnvSuffix = abi.uppercase(Locale.ROOT).replace('-', '_')

        val gameDirProps = if (isPrimary) {
            listOf("starsector.gameDir")
        } else {
            listOf("starsector.gameDir.$abi", "starsector.gameDir.$shortId")
        }
        val gameDirEnvs = if (isPrimary) {
            listOf("SSOPTIMIZER_GAME_DIR")
        } else {
            listOf("SSOPTIMIZER_GAME_DIR_$abiEnvSuffix", "SSOPTIMIZER_GAME_DIR_$shortUpper")
        }
        val obfDirProps = if (isPrimary) {
            listOf("ssoptimizer.obfGameDir", "standalone.obfGameDir")
        } else {
            listOf(
                "ssoptimizer.obfGameDir.$abi",
                "ssoptimizer.obfGameDir.$shortId",
                "standalone.obfGameDir.$abi",
                "standalone.obfGameDir.$shortId"
            )
        }
        val obfDirEnvs = if (isPrimary) {
            listOf("SSOPTIMIZER_OBF_GAME_DIR")
        } else {
            listOf("SSOPTIMIZER_OBF_GAME_DIR_$abiEnvSuffix", "SSOPTIMIZER_OBF_GAME_DIR_$shortUpper")
        }

        val installDir = project.providers.provider {
            val raw = LocalProperties.resolve(
                project = project,
                gradleProperties = gameDirProps,
                envVariables = gameDirEnvs,
                localProperties = gameDirProps
            ) ?: return@provider null
            GameWorkspaceLayout.detectGameRootDir(LocalProperties.resolvePath(project.rootDir, raw))
        }

        val coreDir = project.providers.provider {
            val explicitObfDir = LocalProperties.resolve(
                project = project,
                gradleProperties = obfDirProps,
                envVariables = obfDirEnvs,
                localProperties = obfDirProps
            )
            if (explicitObfDir != null) {
                return@provider GameWorkspaceLayout.detectCoreDir(LocalProperties.resolvePath(project.rootDir, explicitObfDir))
            }
            val installRoot = installDir.orNull ?: return@provider null
            GameWorkspaceLayout.detectCoreDir(installRoot)
        }

        val obfCoreFilesProvider = coreDir.map { dir ->
            GameWorkspaceLayout.CORE_JAR_NAMES.map { File(dir, it) }.filter { it.isFile }
        }.orElse(emptyList())

        val baseLibraryProvider = coreDir.map { dir ->
            val fromCore = GameWorkspaceLayout.filterLibraryJars(dir)
            if (fromCore.isNotEmpty()) {
                fromCore
            } else {
                val fromInstall = installDir.orNull?.let { GameWorkspaceLayout.detectCoreDir(it) }
                val installLibs = GameWorkspaceLayout.filterLibraryJars(fromInstall)
                if (installLibs.isNotEmpty() || fallbackLibraries == null) {
                    installLibs
                } else {
                    fallbackLibraries.getOrElse(emptyList())
                }
            }
        }
        val libraryFilesProvider = if (fallbackLibraries != null) {
            baseLibraryProvider.orElse(fallbackLibraries)
        } else {
            baseLibraryProvider.orElse(emptyList())
        }

        val fallbackXstreamFiles = project.files(libraryFilesProvider.map { libsList ->
            if (GameWorkspaceLayout.hasXstreamLibrary(libsList)) {
                emptySet<File>()
            } else {
                xstreamConfig.files
            }
        })

        val taskName = if (isPrimary) "prepareNamedGameJars" else "prepareNamedGameJars_$shortId"
        val taskDescription = if (isPrimary) {
            "将本地原版 Starsector 核心 JAR 重映射为 named 并清洗非法 JVM 标识符"
        } else {
            "将本地 Starsector ${target.version} ($abi) 核心 JAR 重映射为 named 并清洗非法 JVM 标识符"
        }
        val prepareTask = project.tasks.register(taskName, PrepareNamedGameJarsTask::class.java) {
            group = "game workspace"
            description = taskDescription
            mappingFile.fileProvider(mappingFileProvider.map { file -> if (file.isFile) file else null })
            obfCoreJars.from(obfCoreFilesProvider)
            libraryJars.from(libraryFilesProvider)
            libraryJars.from(fallbackXstreamFiles)
            libraryJars.from(lwjglyCompileJar)
            sanitizerVersion.set("1")
            outputDir.set(project.layout.buildDirectory.dir(outputSubDir))
        }

        val obfCoreJars = project.files(obfCoreFilesProvider)
        val namedCoreJars = project.files(prepareTask.map { task ->
            GameWorkspaceLayout.CORE_JAR_NAMES.map { name -> task.outputDir.file(name).get().asFile }
        })
        val gameLibraryJars = project.files(libraryFilesProvider)

        val exported = mapOf<String, Any>(
            "abi" to abi,
            "version" to target.version,
            "shortId" to shortId,
            "isPrimary" to isPrimary,
            "mappingFile" to mappingFileProvider,
            "isSubset" to isSubsetProvider,
            "mappingSource" to mappingSourceProvider,
            "prepareTask" to prepareTask,
            "obfCoreDir" to coreDir,
            "obfCoreJars" to obfCoreJars,
            "namedCoreJars" to namedCoreJars,
            "gameLibraryJars" to gameLibraryJars,
            "xstreamLibraryFiles" to fallbackXstreamFiles
        )
        return TargetWorkspace(
            installDir = installDir,
            coreDir = coreDir,
            libraryFilesProvider = libraryFilesProvider,
            prepareTask = prepareTask,
            obfCoreJars = obfCoreJars,
            namedCoreJars = namedCoreJars,
            gameLibraryJars = gameLibraryJars,
            xstreamLibraryFiles = fallbackXstreamFiles,
            exported = exported
        )
    }

    companion object {
        private val LWJGL3_ARTIFACTS = listOf("lwjgl", "lwjgl-opengl", "lwjgl-openal", "lwjgl-sdl")
    }
}
