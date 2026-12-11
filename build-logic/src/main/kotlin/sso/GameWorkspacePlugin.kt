package sso

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import java.io.File

/**
 * 解析本地原版 Starsector 游戏目录并注册增量反混淆任务 prepareNamedGameJars。
 */
class GameWorkspacePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.apply(MappingPlugin::class.java)
        val mappingExt = project.extensions.getByType(MappingExtension::class.java)
        val ext = project.extensions.create("ssoGameWorkspace", GameWorkspaceExtension::class.java, project)

        val xstreamConfig = project.configurations.create("ssoWorkspaceXstream") {
            isCanBeConsumed = false
            isCanBeResolved = true
            isTransitive = false
            attributes {
                attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
                attribute(Category.CATEGORY_ATTRIBUTE, project.objects.named(Category::class.java, Category.LIBRARY))
                attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, project.objects.named(LibraryElements::class.java, LibraryElements.JAR))
                attribute(Bundling.BUNDLING_ATTRIBUTE, project.objects.named(Bundling::class.java, Bundling.EXTERNAL))
            }
        }
        val libs = project.extensions.getByType(VersionCatalogsExtension::class.java).named("libs")
        project.dependencies.add(xstreamConfig.name, libs.findLibrary("xstream").get())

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
            sanitizerVersion.set("1")
            outputDir.set(
                project.layout.buildDirectory.dir(mappingExt.gameAbi.map { abi -> "game-workspace/$abi/named" })
            )
        }

        ext.prepareTask = prepareTask
        ext.gameDir = rawGameInstallDir
        ext.obfCoreDir = resolvedCoreDir
        ext.obfCoreJars = project.files(obfCoreFilesProvider)
        ext.namedCoreJars = project.files(prepareTask.map { task ->
            GameWorkspaceLayout.CORE_JAR_NAMES.map { name -> task.outputDir.file(name).get().asFile }
        })
        ext.gameLibraryJars = project.files(libraryFilesProvider)
        ext.xstreamLibraryFiles = fallbackXstreamFiles

        // 导出纯 Gradle API 类型属性，便于 apply(from = ...) 独立脚本安全消费。
        project.extensions.extraProperties["ssoGameWorkspace.prepareTask"] = prepareTask
        project.extensions.extraProperties["ssoGameWorkspace.gameDir"] = ext.gameDir
        project.extensions.extraProperties["ssoGameWorkspace.obfCoreJars"] = ext.obfCoreJars
        project.extensions.extraProperties["ssoGameWorkspace.namedCoreJars"] = ext.namedCoreJars
        project.extensions.extraProperties["ssoGameWorkspace.gameLibraryJars"] = ext.gameLibraryJars
        project.extensions.extraProperties["ssoGameWorkspace.xstreamLibraryFiles"] = ext.xstreamLibraryFiles
    }
}
