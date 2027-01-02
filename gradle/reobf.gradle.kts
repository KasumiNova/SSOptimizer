import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.bundling.Jar
import java.io.File
import java.util.function.Function

@Suppress("UNCHECKED_CAST")
val targets = extra["ssoTargets"] as List<Map<String, Any>>

@Suppress("UNCHECKED_CAST")
val detectCoreJarVersion = extra["ssoGameWorkspace.detectCoreJarVersion"] as Function<File, String>
val prepareLwjglyTask = extra["ssoGameWorkspace.prepareLwjglyTask"] as TaskProvider<*>
val lwjglyCompileJar = extra["ssoGameWorkspace.lwjglyCompileJar"] as FileCollection

val toolClasspath = configurations.create("releaseReobfTool") {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
    }
}
dependencies.add(toolClasspath.name, project(":tools:reobf"))

val app = project(":modules:platform:sso-app")
val host = project(":modules:platform:sso-host-standalone")
val util = project(":modules:common:sso-util")
val utilJar = provider { util.tasks.named<Jar>("jar").get().archiveFile.get().asFile }
val ssoJson = project(":modules:common:sso-json")
val ssoJsonJar = provider { ssoJson.tasks.named<Jar>("jar").get().archiveFile.get().asFile }
val stride = project(":modules:common:stride")
val strideJar = provider { stride.tasks.named<Jar>("jar").get().archiveFile.get().asFile }
val flare2d = project(":modules:common:flare2d")
val flare2dJar = provider { flare2d.tasks.named<Jar>("jar").get().archiveFile.get().asFile }
val flare2dGlBridge = project(":modules:common:flare2d-glbridge")
val flare2dGlBridgeJar = provider { flare2dGlBridge.tasks.named<Jar>("jar").get().archiveFile.get().asFile }
val compilerDirectivesTemplate = rootProject.file(
    "modules/platform/sso-standalone/src/main/resources/ssoptimizer/compiler-directives-named.json",
)

val allJobs = mutableListOf<TaskProvider<JavaExec>>()

for (target in targets) {
    val targetAbi = target["abi"] as String
    val targetVersion = target["version"] as String
    val shortId = target["shortId"] as String
    val isPrimary = target["isPrimary"] as Boolean

    @Suppress("UNCHECKED_CAST")
    val mappingProvider = target["mappingFile"] as Provider<File>

    @Suppress("UNCHECKED_CAST")
    val prepareNamedTask = target["prepareTask"] as TaskProvider<*>

    @Suppress("UNCHECKED_CAST")
    val fetchTask = target["fetchTask"] as? TaskProvider<*>
    val obfCoreJars = target["obfCoreJars"] as FileCollection
    val namedCoreJars = target["namedCoreJars"] as FileCollection
    val gameLibraryJars = target["gameLibraryJars"] as FileCollection
    val xstreamLibraryFiles = target["xstreamLibraryFiles"] as FileCollection

    val output = layout.buildDirectory.dir("reobf/$targetAbi")
    val suffix = if (isPrimary) "" else "_$shortId"

    val targetJobs = listOf(Triple("Payload", app, "standalonePayload"), Triple("Host", host, "obfJar")).map { (kind, component, jarTask) ->
        val input = provider { component.tasks.named<Jar>(jarTask).get().archiveFile.get().asFile }
        val dest = output.map { it.file("${kind.lowercase()}.jar").asFile }
        val libraries = provider {
            val hostLibraries = configurations.getByName("standaloneObfSystemLibraries").files
                .filterNot { file ->
                    val lower = file.name.lowercase()
                    lower.startsWith("lwjgl") || lower.startsWith("lwjgly")
                } + configurations.getByName("standaloneObfGameLibraries").files
            (
                gameLibraryJars.files +
                    lwjglyCompileJar.files +
                    xstreamLibraryFiles.files +
                    hostLibraries +
                    utilJar.get() +
                    ssoJsonJar.get() +
                    strideJar.get() +
                    flare2dJar.get() +
                    flare2dGlBridgeJar.get()
                )
                .distinct()
                .sortedBy { it.name }
        }
        tasks.register<JavaExec>("reobf$kind$suffix") {
            group = "distribution"
            description = "将 $kind 重混淆为 Starsector $targetVersion ($targetAbi)"
            dependsOn(
                prepareNamedTask,
                prepareLwjglyTask,
                "${component.path}:$jarTask",
                "${util.path}:jar",
                "${ssoJson.path}:jar",
                "${stride.path}:jar",
                "${flare2d.path}:jar",
                "${flare2dGlBridge.path}:jar",
            )
            if (fetchTask != null) {
                dependsOn(fetchTask)
            }
            classpath(toolClasspath)
            mainClass.set("github.kasuminova.ssoptimizer.reobf.ReobfMain")
            maxHeapSize = "3g"
            inputs.files(mappingProvider, input, namedCoreJars, obfCoreJars, libraries)
            outputs.file(dest)
            doFirst {
                val mappingFile = mappingProvider.get()
                if (!mappingFile.isFile) {
                    throw GradleException("目标 $targetVersion ($targetAbi) 的映射文件不存在：${mappingFile.absolutePath}")
                }
                val namedFiles = namedCoreJars.files.sortedBy { it.name }
                val gameFiles = obfCoreJars.files.sortedBy { it.name }
                if (gameFiles.size < 4) {
                    val hint = if (isPrimary) {
                        "-Pstarsector.gameDir / -Pssoptimizer.obfGameDir 或 local.properties"
                    } else {
                        "-Pstarsector.gameDir.$shortId / -Pssoptimizer.obfGameDir.$shortId 或 local.properties"
                    }
                    throw GradleException(
                        "目标 $targetVersion ($targetAbi) 未找到完整的 4 个原版游戏核心 JAR，请通过 $hint 配置（或通过 -Pstandalone.targets 限定打包目标）。",
                    )
                }
                val starfarerJar = gameFiles.firstOrNull { it.name == "starfarer_obf.jar" }
                if (starfarerJar != null) {
                    val actualVersion = detectCoreJarVersion.apply(starfarerJar)
                    if (actualVersion != targetVersion) {
                        throw GradleException(
                            "目标 $targetVersion ($targetAbi) 的核心 JAR 版本不匹配：期望 $targetVersion，实际在 ${starfarerJar.absolutePath} 检测到 $actualVersion。",
                        )
                    }
                }
                val arguments = mutableListOf(
                    "--mapping",
                    mappingFile.absolutePath,
                    "--input",
                    input.get().absolutePath,
                    "--output",
                    dest.get().absolutePath,
                )
                for (path in namedFiles) arguments.addAll(listOf("--named", path.absolutePath))
                for (path in gameFiles) arguments.addAll(listOf("--game", path.absolutePath))
                for (path in libraries.get()) arguments.addAll(listOf("--classpath", path.absolutePath))
                args(arguments)
            }
        }
    }
    val directivesDest = output.map { it.file("compiler-directives.json").asFile }
    val directivesJob = tasks.register<JavaExec>("reobfCompilerDirectives$suffix") {
        group = "distribution"
        description = "将编译器指令投影为 Starsector $targetVersion ($targetAbi)"
        if (fetchTask != null) {
            dependsOn(fetchTask)
        }
        classpath(toolClasspath)
        mainClass.set("github.kasuminova.ssoptimizer.reobf.CompilerDirectivesReobf")
        inputs.files(mappingProvider, compilerDirectivesTemplate)
        outputs.file(directivesDest)
        doFirst {
            val mappingFile = mappingProvider.get()
            if (!mappingFile.isFile) {
                throw GradleException("目标 $targetVersion ($targetAbi) 的映射文件不存在：${mappingFile.absolutePath}")
            }
            if (!compilerDirectivesTemplate.isFile) {
                throw GradleException("编译器指令模板文件不存在：${compilerDirectivesTemplate.absolutePath}")
            }
            args(
                "--mapping",
                mappingFile.absolutePath,
                "--input",
                compilerDirectivesTemplate.absolutePath,
                "--output",
                directivesDest.get().absolutePath,
            )
        }
    }
    allJobs.addAll(targetJobs)
    allJobs.add(directivesJob)
}

tasks.register("reobfRelease") {
    group = "distribution"
    description = "生成与全部选定游戏版本 ABI 匹配的 obf 归档"
    dependsOn(allJobs)
}
