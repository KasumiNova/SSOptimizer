package sso

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import java.io.File
import java.util.Locale

/**
 * 解析本地原版 Starsector 游戏目录，注册离线 LWJGL3+LWJGLY 预合并任务与增量反混淆任务 prepareNamedGameJars。
 */
class GameWorkspacePlugin : Plugin<Project> {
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

        val xstreamConfig = createJarConfiguration(project, "ssoWorkspaceXstream", transitive = false)
        project.dependencies.add(xstreamConfig.name, libs.findLibrary("xstream").get())

        val lwjgl3Config = createJarConfiguration(project, "ssoWorkspaceLwjgl3", transitive = false)
        for (alias in listOf("lwjgl3-core", "lwjgl3-opengl", "lwjgl3-openal", "lwjgl3-sdl")) {
            project.dependencies.add(lwjgl3Config.name, libs.findLibrary(alias).get())
        }

        val lwjglyConfig = createJarConfiguration(project, "ssoWorkspaceLwjgly", transitive = false)
        project.dependencies.add(lwjglyConfig.name, libs.findLibrary("lwjgly").get())
        project.dependencies.add(lwjglyConfig.name, libs.findLibrary("lwjgly-spi").get())

        val lwjglyToolConfig = createJarConfiguration(project, "ssoWorkspaceLwjglyTool", transitive = false)
        project.dependencies.add(lwjglyToolConfig.name, libs.findLibrary("lwjgly").get())
        project.dependencies.add(lwjglyToolConfig.name, libs.findLibrary("lwjgly-spi").get())
        project.dependencies.add(lwjglyToolConfig.name, libs.findLibrary("asm").get())
        project.dependencies.add(lwjglyToolConfig.name, libs.findLibrary("asm-tree").get())
        project.dependencies.add(lwjglyToolConfig.name, libs.findLibrary("asm-commons").get())

        val lwjglNativesConfig = createJarConfiguration(project, "ssoWorkspaceLwjglNatives", transitive = false)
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

        val rawGameInstallDir = project.providers.provider {
            val raw = LocalProperties.resolve(
                project = project,
                gradleProperties = listOf("starsector.gameDir"),
                envVariables = listOf("SSOPTIMIZER_GAME_DIR"),
                localProperties = listOf("starsector.gameDir")
            ) ?: return@provider null
            GameWorkspaceLayout.detectGameRootDir(LocalProperties.resolvePath(project.rootDir, raw))
        }

        val resolvedCoreDir = project.providers.provider {
            val explicitObfDir = LocalProperties.resolve(
                project = project,
                gradleProperties = listOf("ssoptimizer.obfGameDir", "standalone.obfGameDir"),
                envVariables = listOf("SSOPTIMIZER_OBF_GAME_DIR"),
                localProperties = listOf("ssoptimizer.obfGameDir", "standalone.obfGameDir")
            )
            if (explicitObfDir != null) {
                return@provider GameWorkspaceLayout.detectCoreDir(LocalProperties.resolvePath(project.rootDir, explicitObfDir))
            }
            val installRoot = rawGameInstallDir.orNull ?: return@provider null
            GameWorkspaceLayout.detectCoreDir(installRoot)
        }

        val obfCoreFilesProvider = resolvedCoreDir.map { dir ->
            GameWorkspaceLayout.CORE_JAR_NAMES.map { File(dir, it) }.filter { it.isFile }
        }.orElse(emptyList())

        val libraryFilesProvider = resolvedCoreDir.map { dir ->
            val fromCore = GameWorkspaceLayout.filterLibraryJars(dir)
            if (fromCore.isNotEmpty()) {
                fromCore
            } else {
                // 当 obfGameDir 仅包含 4 核心 JAR 时，若同时配置了 starsector.gameDir，从游戏目录补充第三方库。
                val fallbackInstall = rawGameInstallDir.orNull?.let { GameWorkspaceLayout.detectCoreDir(it) }
                GameWorkspaceLayout.filterLibraryJars(fallbackInstall)
            }
        }.orElse(emptyList())

        val fallbackXstreamFiles = project.files(libraryFilesProvider.map { libsList ->
            if (GameWorkspaceLayout.hasXstreamLibrary(libsList)) {
                emptySet<File>()
            } else {
                xstreamConfig.files
            }
        })

        val prepareTask = project.tasks.register("prepareNamedGameJars", PrepareNamedGameJarsTask::class.java) {
            group = "game workspace"
            description = "将本地原版 Starsector 核心 JAR 重映射为 named 并清洗非法 JVM 标识符"
            mappingFile.fileProvider(mappingExt.mappingFile.map { file -> if (file.isFile) file else null })
            obfCoreJars.from(obfCoreFilesProvider)
            libraryJars.from(libraryFilesProvider)
            libraryJars.from(fallbackXstreamFiles)
            libraryJars.from(lwjglyCompileJar)
            sanitizerVersion.set("1")
            outputDir.set(
                project.layout.buildDirectory.dir(mappingExt.gameAbi.map { abi -> "game-workspace/$abi/named" })
            )
        }

        ext.prepareTask = prepareTask
        ext.prepareLwjglyTask = prepareLwjglyTask
        ext.gameDir = rawGameInstallDir
        ext.obfCoreDir = resolvedCoreDir
        ext.obfCoreJars = project.files(obfCoreFilesProvider)
        ext.namedCoreJars = project.files(prepareTask.map { task ->
            GameWorkspaceLayout.CORE_JAR_NAMES.map { name -> task.outputDir.file(name).get().asFile }
        })
        ext.gameLibraryJars = project.files(libraryFilesProvider)
        ext.xstreamLibraryFiles = fallbackXstreamFiles
        ext.lwjglyCompileJar = lwjglyCompileJar
        ext.lwjglNativeFiles = lwjglNativeFiles
        ext.lwjglLibraryFiles = lwjglyCompileJar
        ext.lwjglRuntimeFiles = lwjglRuntimeFiles

        // 导出纯 Gradle API 类型属性，便于 apply(from = ...) 独立脚本安全消费。
        project.extensions.extraProperties["ssoGameWorkspace.prepareTask"] = prepareTask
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

        val primaryAbi = mappingExt.gameAbi.get()
        val selectedTargets = GameTargets.resolveSelected(project, primaryAbi)
        val exportedTargets = selectedTargets.map { target ->
            if (target.abi == primaryAbi) {
                mapOf<String, Any>(
                    "abi" to target.abi,
                    "version" to target.version,
                    "shortId" to target.shortId,
                    "isPrimary" to true,
                    "mappingFile" to mappingExt.mappingFile,
                    "isSubset" to mappingExt.isSubset,
                    "mappingSource" to mappingExt.sourceDescription,
                    "prepareTask" to prepareTask,
                    "obfCoreDir" to resolvedCoreDir,
                    "obfCoreJars" to ext.obfCoreJars,
                    "namedCoreJars" to ext.namedCoreJars,
                    "gameLibraryJars" to ext.gameLibraryJars,
                    "xstreamLibraryFiles" to ext.xstreamLibraryFiles
                )
            } else {
                registerExtraTargetWorkspace(
                    project = project,
                    target = target,
                    primaryAbi = primaryAbi,
                    fallbackLibraries = libraryFilesProvider,
                    xstreamConfig = xstreamConfig,
                    lwjglyCompileJar = lwjglyCompileJar
                )
            }
        }
        project.extensions.extraProperties["ssoTargets"] = exportedTargets
        project.extensions.extraProperties["ssoGameWorkspace.detectCoreJarVersion"] =
            java.util.function.Function<File, String> { file -> GameTargets.detectCoreJarVersion(file) }
    }

    private fun registerExtraTargetWorkspace(
        project: Project,
        target: GameTarget,
        primaryAbi: String,
        fallbackLibraries: org.gradle.api.provider.Provider<List<File>>,
        xstreamConfig: Configuration,
        lwjglyCompileJar: org.gradle.api.file.FileCollection
    ): Map<String, Any> {
        val abi = target.abi
        val shortId = target.shortId
        val shortUpper = shortId.uppercase(Locale.ROOT)
        val abiEnvSuffix = abi.uppercase(Locale.ROOT).replace('-', '_')

        val resolvedMapping = project.providers.provider {
            MappingPlugin.resolveMappingForTarget(project, target, primaryAbi)
        }
        val targetMappingFile = resolvedMapping.map { it.file }
        val targetIsSubset = resolvedMapping.map { it.isSubset }
        val targetMappingSource = resolvedMapping.map { it.sourceDescription }

        val targetInstallDir = project.providers.provider {
            val raw = LocalProperties.resolve(
                project = project,
                gradleProperties = listOf("starsector.gameDir.$abi", "starsector.gameDir.$shortId"),
                envVariables = listOf("SSOPTIMIZER_GAME_DIR_$abiEnvSuffix", "SSOPTIMIZER_GAME_DIR_$shortUpper"),
                localProperties = listOf("starsector.gameDir.$abi", "starsector.gameDir.$shortId")
            ) ?: return@provider null
            GameWorkspaceLayout.detectGameRootDir(LocalProperties.resolvePath(project.rootDir, raw))
        }

        val targetCoreDir = project.providers.provider {
            val explicitObfDir = LocalProperties.resolve(
                project = project,
                gradleProperties = listOf(
                    "ssoptimizer.obfGameDir.$abi",
                    "ssoptimizer.obfGameDir.$shortId",
                    "standalone.obfGameDir.$abi",
                    "standalone.obfGameDir.$shortId"
                ),
                envVariables = listOf(
                    "SSOPTIMIZER_OBF_GAME_DIR_$abiEnvSuffix",
                    "SSOPTIMIZER_OBF_GAME_DIR_$shortUpper"
                ),
                localProperties = listOf(
                    "ssoptimizer.obfGameDir.$abi",
                    "ssoptimizer.obfGameDir.$shortId",
                    "standalone.obfGameDir.$abi",
                    "standalone.obfGameDir.$shortId"
                )
            )
            if (explicitObfDir != null) {
                return@provider GameWorkspaceLayout.detectCoreDir(LocalProperties.resolvePath(project.rootDir, explicitObfDir))
            }
            val installRoot = targetInstallDir.orNull ?: return@provider null
            GameWorkspaceLayout.detectCoreDir(installRoot)
        }

        val targetObfCoreFiles = targetCoreDir.map { dir ->
            GameWorkspaceLayout.CORE_JAR_NAMES.map { File(dir, it) }.filter { it.isFile }
        }.orElse(emptyList())

        val targetLibraryFiles = targetCoreDir.map { dir ->
            val fromCore = GameWorkspaceLayout.filterLibraryJars(dir)
            if (fromCore.isNotEmpty()) {
                fromCore
            } else {
                val fromInstall = targetInstallDir.orNull?.let { GameWorkspaceLayout.detectCoreDir(it) }
                val installLibs = GameWorkspaceLayout.filterLibraryJars(fromInstall)
                if (installLibs.isNotEmpty()) installLibs else fallbackLibraries.getOrElse(emptyList())
            }
        }.orElse(fallbackLibraries)

        val targetFallbackXstream = project.files(targetLibraryFiles.map { libsList ->
            if (GameWorkspaceLayout.hasXstreamLibrary(libsList)) {
                emptySet<File>()
            } else {
                xstreamConfig.files
            }
        })

        val targetPrepareTask = project.tasks.register("prepareNamedGameJars_$shortId", PrepareNamedGameJarsTask::class.java) {
            group = "game workspace"
            description = "将本地 Starsector ${target.version} ($abi) 核心 JAR 重映射为 named 并清洗非法 JVM 标识符"
            mappingFile.fileProvider(targetMappingFile.map { file -> if (file.isFile) file else null })
            obfCoreJars.from(targetObfCoreFiles)
            libraryJars.from(targetLibraryFiles)
            libraryJars.from(targetFallbackXstream)
            libraryJars.from(lwjglyCompileJar)
            sanitizerVersion.set("1")
            outputDir.set(project.layout.buildDirectory.dir("game-workspace/$abi/named"))
        }

        val targetObfCoreJars = project.files(targetObfCoreFiles)
        val targetNamedCoreJars = project.files(targetPrepareTask.map { task ->
            GameWorkspaceLayout.CORE_JAR_NAMES.map { name -> task.outputDir.file(name).get().asFile }
        })
        val targetGameLibraryJars = project.files(targetLibraryFiles)

        return mapOf(
            "abi" to abi,
            "version" to target.version,
            "shortId" to shortId,
            "isPrimary" to false,
            "mappingFile" to targetMappingFile,
            "isSubset" to targetIsSubset,
            "mappingSource" to targetMappingSource,
            "prepareTask" to targetPrepareTask,
            "obfCoreDir" to targetCoreDir,
            "obfCoreJars" to targetObfCoreJars,
            "namedCoreJars" to targetNamedCoreJars,
            "gameLibraryJars" to targetGameLibraryJars,
            "xstreamLibraryFiles" to targetFallbackXstream
        )
    }

    private fun createJarConfiguration(project: Project, name: String, transitive: Boolean): Configuration {
        return project.configurations.create(name) {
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
    }

    companion object {
        private val LWJGL3_ARTIFACTS = listOf("lwjgl", "lwjgl-opengl", "lwjgl-openal", "lwjgl-sdl")
    }
}
