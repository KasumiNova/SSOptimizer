import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.bundling.Jar
import java.io.File

@Suppress("UNCHECKED_CAST")
val abi = (extra["ssoMapping.gameAbi"] as Provider<String>).get()
@Suppress("UNCHECKED_CAST")
val mappingProvider = extra["ssoMapping.mappingFile"] as Provider<File>
@Suppress("UNCHECKED_CAST")
val prepareNamedTask = extra["ssoGameWorkspace.prepareTask"] as TaskProvider<*>
val prepareLwjglyTask = extra["ssoGameWorkspace.prepareLwjglyTask"] as TaskProvider<*>
val obfCoreJars = extra["ssoGameWorkspace.obfCoreJars"] as FileCollection
val namedCoreJars = extra["ssoGameWorkspace.namedCoreJars"] as FileCollection
val gameLibraryJars = extra["ssoGameWorkspace.gameLibraryJars"] as FileCollection
val xstreamLibraryFiles = extra["ssoGameWorkspace.xstreamLibraryFiles"] as FileCollection
val lwjglyCompileJar = extra["ssoGameWorkspace.lwjglyCompileJar"] as FileCollection

val output = layout.buildDirectory.dir("reobf/$abi")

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

val jobs = listOf(Triple("Payload", app, "standalonePayload"), Triple("Host", host, "obfJar")).map { (kind, component, jarTask) ->
    val input = provider { component.tasks.named<Jar>(jarTask).get().archiveFile.get().asFile }
    val dest = output.map { it.file("${kind.lowercase()}.jar").asFile }
    val libraries = provider {
        val hostLibraries = configurations.getByName("standaloneObfSystemLibraries").files
            .filterNot { file ->
                val lower = file.name.lowercase()
                lower.startsWith("lwjgl") || lower.startsWith("lwjgly")
            } + configurations.getByName("standaloneObfGameLibraries").files
        (gameLibraryJars.files + lwjglyCompileJar.files + xstreamLibraryFiles.files + hostLibraries + utilJar.get())
            .distinct()
            .sortedBy { it.name }
    }
    tasks.register<JavaExec>("reobf$kind") {
        group = "distribution"
        dependsOn(prepareNamedTask, prepareLwjglyTask, "${component.path}:$jarTask", "${util.path}:jar")
        classpath(toolClasspath)
        mainClass.set("github.kasuminova.ssoptimizer.reobf.ReobfMain")
        maxHeapSize = "3g"
        inputs.files(mappingProvider, input, namedCoreJars, obfCoreJars, libraries)
        outputs.file(dest)
        doFirst {
            val mappingFile = mappingProvider.get()
            if (!mappingFile.isFile) {
                throw GradleException("映射文件不存在：${mappingFile.absolutePath}")
            }
            val namedFiles = namedCoreJars.files.sortedBy { it.name }
            val gameFiles = obfCoreJars.files.sortedBy { it.name }
            if (gameFiles.size < 4) {
                throw GradleException("未找到完整的 4 个原版游戏核心 JAR，请通过 -Pstarsector.gameDir / -Pssoptimizer.obfGameDir 或 local.properties 配置。")
            }
            val arguments = mutableListOf(
                "--mapping", mappingFile.absolutePath,
                "--input", input.get().absolutePath,
                "--output", dest.get().absolutePath
            )
            for (path in namedFiles) arguments.addAll(listOf("--named", path.absolutePath))
            for (path in gameFiles) arguments.addAll(listOf("--game", path.absolutePath))
            for (path in libraries.get()) arguments.addAll(listOf("--classpath", path.absolutePath))
            args(arguments)
        }
    }
}

tasks.register("reobfRelease") {
    group = "distribution"
    description = "生成与原版游戏 ABI 匹配的 obf 归档"
    dependsOn(jobs)
}
