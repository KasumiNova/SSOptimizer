import org.apache.tools.ant.filters.FixCrLfFilter
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import java.io.File

val sources = rootProject.file("packaging/standalone")
val base = layout.buildDirectory.dir("standalone")
val versionId = providers.gradleProperty("standalone.version").orElse(project.version.toString()).get()
val os = System.getProperty("os.name").lowercase()
val target = providers.gradleProperty("ssoptimizer.native.target").orElse(providers.gradleProperty("starsector.platform"))
    .orElse(if (os.contains("windows")) "windows" else "linux").get().lowercase()
val nativeModules = mapOf(
    "font" to "sso-font:native-font",
    "ime" to "sso-ime:native-ime",
    "render" to "sso-render:native-render",
    "loading" to "sso-loading:native-loading",
    "texcompress" to "sso-loading:native-texcompress"
)

val flavors = listOf("obf", "dev")
@Suppress("UNCHECKED_CAST")
val abi = (extra["ssoMapping.gameAbi"] as Provider<String>).get()
@Suppress("UNCHECKED_CAST")
val mappingProvider = extra["ssoMapping.mappingFile"] as Provider<File>
@Suppress("UNCHECKED_CAST")
val isSubsetMappingProvider = extra["ssoMapping.isSubset"] as Provider<Boolean>
@Suppress("UNCHECKED_CAST")
val allowSubsetDevProvider = extra["ssoMapping.allowSubsetDev"] as Provider<Boolean>

repositories {
    maven { url = uri("https://maven.fabricmc.net/"); content { includeModule("net.fabricmc", "tiny-remapper") } }
    maven { url = uri("https://nexus.gtnewhorizons.com/repository/releases/"); content { includeGroup("com.gtnewhorizons.retrofuturabootstrap") } }
    maven { url = uri("https://maven.cleanroommc.com/"); content { includeGroup("com.cleanroommc") } }
}

val lwjgl3Version = extensions.getByType<VersionCatalogsExtension>()
    .named("libs")
    .findVersion("lwjgl3")
    .get()
    .requiredVersion

val lwjglNatives = listOf("linux", "windows").associateWith { platform ->
    configurations.create("standaloneLwjglNatives${platform.replaceFirstChar(Char::uppercase)}") {
        isCanBeResolved = true
        isCanBeConsumed = false
        isTransitive = false
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
            attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
            attribute(org.gradle.api.attributes.java.TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(org.gradle.api.attributes.java.TargetJvmEnvironment.STANDARD_JVM))
        }
    }.also { config ->
        for (artifact in listOf("lwjgl", "lwjgl-opengl", "lwjgl-openal", "lwjgl-sdl")) {
            dependencies.add(config.name, "org.lwjgl:$artifact:$lwjgl3Version:natives-$platform@jar")
        }
    }
}

fun lockedLibraries(flavor: String, libraries: List<List<String>>) = listOf("lib", "game-lib").associateWith { domain ->
    configurations.create("standalone${flavor.replaceFirstChar(Char::uppercase)}" + if (domain == "lib") "SystemLibraries" else "GameLibraries") {
        isCanBeResolved = true
        isCanBeConsumed = false
        isTransitive = false
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
            attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
            attribute(org.gradle.api.attributes.java.TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(org.gradle.api.attributes.java.TargetJvmEnvironment.STANDARD_JVM))
        }
    }.also { config -> libraries.filter { it[0] == domain }.forEach { dependencies.add(config.name, it[1] + "@jar") } }
}

val helper = sources.resolve("ReleaseFiles.java")
fun Task.releaseTool(vararg args: String) {
    val java = File(System.getProperty("java.home"), if (os.contains("windows")) "bin/java.exe" else "bin/java")
    val process = ProcessBuilder(listOf(java.absolutePath, helper.absolutePath) + args).redirectErrorStream(true).start()
    val diagnostic = process.inputStream.bufferedReader().use { it.readText() }
    val status = process.waitFor()
    if (status != 0) throw GradleException("发行工具 ${args.first()} 退出：$status\n$diagnostic")
}

fun ensureDevMappingAllowed() {
    val mappingFile = mappingProvider.get()
    if (!mappingFile.isFile) {
        throw GradleException("映射文件不存在：${mappingFile.absolutePath}")
    }
    if (isSubsetMappingProvider.get() && !allowSubsetDevProvider.get()) {
        throw GradleException(
            "构建 Standalone dev 运行目录需要全量映射，当前仅解析到公开最小子集 (${mappingFile.name})。\n" +
                "请通过 -Pssoptimizer.mapping / -Pssoptimizer.privateMappingDir 或 local.properties 配置全量映射；\n" +
                "若确需使用公开子集进行本地调试，请显式传入 -Pssoptimizer.allowSubsetDev=true。"
        )
    }
}

val mapOut = base.map { it.file("prepared/mappings/game-full.tiny.gz").asFile }
val prepareMapping = tasks.register("prepareStandaloneMapping") {
    inputs.files(mappingProvider, helper)
    outputs.file(mapOut)
    doFirst { ensureDevMappingAllowed() }
    doLast { releaseTool("mapping", mappingProvider.get().absolutePath, mapOut.get().absolutePath) }
}

val jdkHome = providers.gradleProperty("standalone.windowsJdk").orNull?.let(rootProject::file)
val jdkZip = providers.gradleProperty("standalone.windowsJdkZip").orNull?.let(rootProject::file)
val jdkUrl = providers.gradleProperty("standalone.windowsJdkUrl").orElse("https://cdn.azul.com/zulu/bin/zulu25.38.201-ca-jdk25.0.5.1-win_x64.zip")
val jdkOut = base.map { it.dir("prepared/runtime").asFile }
val prepareJdk = tasks.register("prepareStandaloneWindowsJdk") {
    inputs.file(helper)
    inputs.property("source", jdkUrl)
    jdkHome?.let { inputs.dir(it) }
    jdkZip?.let { inputs.file(it) }
    outputs.dir(jdkOut)
    doLast {
        require(jdkHome == null || jdkZip == null) { "standalone.windowsJdk 与 standalone.windowsJdkZip 只能指定一项" }
        val urlText = jdkUrl.get()
        val cacheName = java.net.URI.create(urlText).path.substringAfterLast('/').ifBlank { "windows-jdk.zip" }
        val cache = gradle.gradleUserHomeDir.resolve("caches/ssoptimizer/$cacheName")
        releaseTool("jdk", jdkOut.get().absolutePath, jdkHome?.absolutePath ?: "", jdkZip?.absolutePath ?: "", urlText, cache.absolutePath, gradle.startParameter.isOffline.toString())
    }
}

fun moduleArchive(path: String, task: String) = provider {
    val archive = project(":modules:platform:$path").tasks.getByName(task) as AbstractArchiveTask
    archive.archiveFile.get().asFile
}

val rfbName = "RetroFuturaBootstrap-1.0.12.jar"
val rfbPatchSource = sources.resolve("PatchRfbDelegation.java")
val rfbPatchLibraries = configurations.create("standaloneRfbPatchLibraries") {
    isCanBeResolved = true
    isCanBeConsumed = false
}
dependencies.add(rfbPatchLibraries.name, "com.gtnewhorizons.retrofuturabootstrap:RetroFuturaBootstrap:1.0.12@jar")
dependencies.add(rfbPatchLibraries.name, "org.ow2.asm:asm-tree:9.10.1")
val upstreamRfb = provider { rfbPatchLibraries.single { it.name == rfbName } }
val patchedRfb = base.map { it.file("prepared/rfb/$rfbName") }
val patchRfb = tasks.register<JavaExec>("patchStandaloneRfb") {
    group = "distribution"
    mainClass.set(rfbPatchSource.absolutePath)
    classpath(rfbPatchLibraries)
    inputs.file(rfbPatchSource)
    outputs.file(patchedRfb)
    doFirst { args(upstreamRfb.get().absolutePath, patchedRfb.get().asFile.absolutePath) }
}

val utilJar = provider {
    val archive = project(":modules:common:sso-util").tasks.getByName("jar") as AbstractArchiveTask
    archive.archiveFile.get().asFile
}

val reobf = layout.buildDirectory.dir("reobf/$abi")
for (flavor in flavors) {
    val obf = flavor == "obf"
    val suffix = flavor.replaceFirstChar(Char::uppercase)
    val lockFile = sources.resolve(if (obf) "libraries-obf.lock" else "libraries.lock")
    val libraries = lockFile.readLines().map { it.split(' ') }
    val locked = lockedLibraries(flavor, libraries)
    val payload = if (obf) reobf.map { it.file("payload.jar").asFile } else moduleArchive("sso-app", "standalonePayload")
    val agentTask = if (obf) "obfJar" else "jar"
    val agent = moduleArchive("sso-standalone", agentTask)
    val host = if (obf) reobf.map { it.file("host.jar").asFile } else moduleArchive("sso-host-standalone", "jar")
    val symbols = if (obf) "sso-obf" else "sso-remap"
    val symbolJar = moduleArchive(symbols, "jar")

    val stageTasks = listOf("linux", "windows").associateWith { platform ->
        val windows = platform == "windows"
        val output = base.map { it.dir("$platform/$flavor") }
        tasks.register<Sync>("stageStandalone${platform.replaceFirstChar(Char::uppercase)}$suffix") {
            group = "distribution"
            description = "准备 Standalone $platform ($flavor) 扁平运行目录"
            dependsOn(patchRfb, ":modules:common:sso-util:jar", ":modules:platform:sso-standalone:$agentTask", ":modules:platform:$symbols:jar")
            if (obf) dependsOn(":reobfRelease")
            else dependsOn(prepareMapping, ":modules:platform:sso-app:standalonePayload", ":modules:platform:sso-host-standalone:jar")
            inputs.files(lockFile, helper)
            inputs.property("versionId", versionId)
            inputs.property("nativeTarget", target)
            inputs.property("gameAbi", abi)
            into(output)
            duplicatesStrategy = DuplicatesStrategy.FAIL
            preserve {
                include("ssoptimizer/work", "ssoptimizer/work/**", "ssoptimizer/runtime", "ssoptimizer/runtime/**")
            }

            if (windows) {
                val crlf = mapOf(
                    "eol" to FixCrLfFilter.CrLf.newInstance("crlf"),
                    "eof" to FixCrLfFilter.AddAsisRemove.newInstance("remove")
                )
                from(sources.resolve("windows/launch-ssoptimizer.bat")) {
                    filter(crlf, FixCrLfFilter::class.java)
                }
                from(sources.resolve("windows/Launch.cmd")) {
                    into("ssoptimizer")
                    filter(crlf, FixCrLfFilter::class.java)
                }
                from(sources.resolve("windows/Config.cmd")) {
                    into("ssoptimizer")
                    filter(crlf, FixCrLfFilter::class.java)
                }
            } else {
                val lf = mapOf(
                    "eol" to FixCrLfFilter.CrLf.newInstance("lf"),
                    "eof" to FixCrLfFilter.AddAsisRemove.newInstance("remove")
                )
                from(sources.resolve("launch-ssoptimizer.sh")) {
                    filePermissions { unix("rwxr-xr-x") }
                    filter(lf, FixCrLfFilter::class.java)
                }
                from(sources.resolve("launch.sh")) {
                    into("ssoptimizer")
                    filePermissions { unix("rwxr-xr-x") }
                    filter(lf, FixCrLfFilter::class.java)
                }
            }

            from(payload) { into("ssoptimizer"); rename { "payload.jar" } }
            from(agent) { into("ssoptimizer"); rename { "agent.jar" } }
            from(host) { into("ssoptimizer/lib"); if (obf) rename { "sso-host-standalone-obf.jar" } }
            from(utilJar) { into("ssoptimizer/lib") }
            from(symbolJar) { into("ssoptimizer/lib") }
            if (!obf) from(mapOut) { into("ssoptimizer/mappings") }
            from(rootProject.file("game-fonts/ttf")) { into("ssoptimizer/fonts"); include("*.ttf", "MiSans-LICENSE.txt") }

            for ((domain, config) in locked) {
                from(config) {
                    into("ssoptimizer/$domain")
                    exclude(rfbName)
                }
            }
            from(lwjglNatives.getValue(platform)) { into("ssoptimizer/lib") }
            from(patchedRfb) { into("ssoptimizer/lib") }
            from(sources.resolve("rfb-license")) { into("ssoptimizer/licenses/retrofuturabootstrap") }
            from(rfbPatchSource) { into("ssoptimizer/licenses/retrofuturabootstrap") }

            for ((module, path) in nativeModules) {
                val sub = project(":modules:features:$path")
                if (windows && os.contains("linux")) {
                    sub.tasks.matching { it.name == "compileWindowsCrossObjects" }.configureEach {
                        mustRunAfter(prepareJdk)
                    }
                }
                dependsOn("${sub.path}:" + if (windows && os.contains("linux")) "linkWindowsCrossSharedLibrary" else "assembleRelease")
                val nativeFile = sub.layout.buildDirectory.file("lib/main/release/" + if (windows) "ssoptimizer_$module.dll" else "libssoptimizer_$module.so")
                from(nativeFile) { into("ssoptimizer/native/$platform") }
            }
            from(provider {
                nativeModules.values.flatMap { path ->
                    val ext = project(":modules:features:$path").extensions.extraProperties
                    @Suppress("UNCHECKED_CAST")
                    (if (windows) ext["windowsRuntimeDlls"] as List<File> else (ext["linuxRuntimeSharedLibs"] as Provider<List<File>>).get())
                }.distinct()
            }) { into("ssoptimizer/native/$platform") }

            doFirst {
                require(platform == target) { "构建 $platform 包时请设置 -Pssoptimizer.native.target=$platform" }
                if (!obf) {
                    ensureDevMappingAllowed()
                }
            }
        }
    }

    tasks.register<Zip>("packageStandaloneWindows$suffix") {
        group = "distribution"
        description = "构建不含 JDK 的 Windows x64 本体包（用于覆盖升级）"
        dependsOn(stageTasks.getValue("windows"))
        archiveFileName.set("SSOptimizer-Standalone-$versionId-windows-x64-$flavor.zip")
        destinationDirectory.set(layout.buildDirectory.dir("distributions"))
        isReproducibleFileOrder = true
        isPreserveFileTimestamps = true
        from(base.map { it.dir("windows/$flavor") }) {
            exclude("ssoptimizer/work", "ssoptimizer/work/**", "ssoptimizer/runtime", "ssoptimizer/runtime/**")
        }
        duplicatesStrategy = DuplicatesStrategy.FAIL
    }

    tasks.register<Zip>("packageStandaloneWindows${suffix}WithJdk") {
        group = "distribution"
        description = "构建含 Zulu Java 25 的 Windows x64 完整安装包（用于首次安装）"
        dependsOn(stageTasks.getValue("windows"), prepareJdk)
        archiveFileName.set("SSOptimizer-Standalone-$versionId-windows-x64-$flavor-with-jdk.zip")
        destinationDirectory.set(layout.buildDirectory.dir("distributions"))
        isReproducibleFileOrder = true
        isPreserveFileTimestamps = true
        from(base.map { it.dir("windows/$flavor") }) {
            exclude("ssoptimizer/work", "ssoptimizer/work/**", "ssoptimizer/runtime", "ssoptimizer/runtime/**")
        }
        from(jdkOut) { into("ssoptimizer/runtime") }
        duplicatesStrategy = DuplicatesStrategy.FAIL
    }
}

for (prefix in listOf("stageStandaloneWindows", "stageStandaloneLinux", "packageStandaloneWindows")) {
    tasks.register(prefix) {
        group = "distribution"
        dependsOn(flavors.map { prefix + it.replaceFirstChar(Char::uppercase) })
    }
}
tasks.register("packageStandaloneWindowsWithJdk") {
    group = "distribution"
    dependsOn(flavors.map { "packageStandaloneWindows${it.replaceFirstChar(Char::uppercase)}WithJdk" })
}
