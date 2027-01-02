import org.apache.tools.ant.filters.FixCrLfFilter
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.bundling.Jar
import java.io.File

val sources = rootProject.file("packaging/standalone")
val base = layout.buildDirectory.dir("standalone")
val versionId = providers.gradleProperty("standalone.version").orElse(project.version.toString()).get()
val os = System.getProperty("os.name").lowercase()
val isLinuxHost = os.contains("linux")
val isWindowsHost = os.contains("windows")
val nativeModules = mapOf(
    "font" to ":modules:features:sso-font:native-font",
    "ime" to ":modules:features:sso-ime:native-ime",
    "render" to ":modules:common:flare2d-glbridge:native-render",
    "loading" to ":modules:features:sso-loading:native-loading",
    "texcompress" to ":modules:features:sso-loading:native-texcompress",
)

val flavors = listOf("obf", "dev")

@Suppress("UNCHECKED_CAST")
val targets = extra["ssoTargets"] as List<Map<String, Any>>

@Suppress("UNCHECKED_CAST")
val allowSubsetDevProvider = extra["ssoMapping.allowSubsetDev"] as Provider<Boolean>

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
            attribute(
                org.gradle.api.attributes.java.TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
                objects.named(org.gradle.api.attributes.java.TargetJvmEnvironment.STANDARD_JVM),
            )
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
            attribute(
                org.gradle.api.attributes.java.TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
                objects.named(org.gradle.api.attributes.java.TargetJvmEnvironment.STANDARD_JVM),
            )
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

fun ensureTargetDevMappingAllowed(targetVersion: String, targetAbi: String, shortId: String, mappingFile: File, isSubset: Boolean) {
    if (!mappingFile.isFile) {
        throw GradleException("目标 $targetVersion ($targetAbi) 的映射文件不存在：${mappingFile.absolutePath}")
    }
    if (isSubset && !allowSubsetDevProvider.get()) {
        throw GradleException(
            "构建 Standalone dev 运行目录需要目标 $targetVersion ($targetAbi) 的全量映射，当前仅解析到公开最小子集 (${mappingFile.name})。\n" +
                "请将全量映射放到 .dev/mappings/$targetAbi.tiny.gz，" +
                "或通过 -Pssoptimizer.mapping.$shortId / -Pssoptimizer.privateMappingDir / local.properties 配置；\n" +
                "若确需使用公开子集进行本地调试，请显式传入 -Pssoptimizer.allowSubsetDev=true。",
        )
    }
}

val preparedMappingsByVersion = LinkedHashMap<String, Provider<File>>()
val prepareMappingTasks = targets.map { targetEntry ->
    val targetAbi = targetEntry["abi"] as String
    val targetVersion = targetEntry["version"] as String
    val shortId = targetEntry["shortId"] as String

    @Suppress("UNCHECKED_CAST")
    val targetMappingProvider = targetEntry["mappingFile"] as Provider<File>

    @Suppress("UNCHECKED_CAST")
    val targetIsSubsetProvider = targetEntry["isSubset"] as Provider<Boolean>
    val mapOut = base.map { it.file("prepared/mappings/$targetVersion.tiny.gz").asFile }
    preparedMappingsByVersion[targetVersion] = mapOut
    tasks.register("prepareStandaloneMapping_$shortId") {
        inputs.files(targetMappingProvider, helper)
        inputs.property("allowSubsetDev", allowSubsetDevProvider)
        inputs.property("isSubset", targetIsSubsetProvider)
        outputs.file(mapOut)
        doFirst {
            ensureTargetDevMappingAllowed(targetVersion, targetAbi, shortId, targetMappingProvider.get(), targetIsSubsetProvider.get())
        }
        doLast {
            releaseTool("mapping", targetMappingProvider.get().absolutePath, mapOut.get().absolutePath)
        }
    }
}

val prepareMapping = tasks.register("prepareStandaloneMapping") {
    group = "distribution"
    description = "为全部选定游戏版本准备 Standalone dev 映射文件"
    dependsOn(prepareMappingTasks)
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
        releaseTool(
            "jdk",
            jdkOut.get().absolutePath,
            jdkHome?.absolutePath ?: "",
            jdkZip?.absolutePath ?: "",
            urlText,
            cache.absolutePath,
            gradle.startParameter.isOffline.toString(),
        )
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
dependencies.add(rfbPatchLibraries.name, "org.apache.logging.log4j:log4j-api:2.25.2")
val upstreamRfb = provider { rfbPatchLibraries.single { it.name == rfbName } }
val patchedRfb = base.map { it.file("prepared/rfb/$rfbName") }
val patchRfb = tasks.register<JavaExec>("patchStandaloneRfb") {
    group = "distribution"
    mainClass.set(rfbPatchSource.absolutePath)
    classpath(rfbPatchLibraries)
    inputs.file(rfbPatchSource)
    outputs.file(patchedRfb)
    doFirst {
        args(
            upstreamRfb.get().absolutePath,
            patchedRfb.get().asFile.absolutePath,
            rfbPatchSource.absolutePath,
        )
    }
}

val utilJar = provider {
    val archive = project(":modules:common:sso-util").tasks.getByName("jar") as AbstractArchiveTask
    archive.archiveFile.get().asFile
}
val ssoJsonJar = provider {
    val archive = project(":modules:common:sso-json").tasks.getByName("jar") as AbstractArchiveTask
    archive.archiveFile.get().asFile
}
val strideJar = provider {
    val archive = project(":modules:common:stride").tasks.getByName("jar") as AbstractArchiveTask
    archive.archiveFile.get().asFile
}
val flare2dJar = provider {
    val archive = project(":modules:common:flare2d").tasks.getByName("jar") as AbstractArchiveTask
    archive.archiveFile.get().asFile
}
val flare2dGlBridgeJar = provider {
    val archive = project(":modules:common:flare2d-glbridge").tasks.getByName("jar") as AbstractArchiveTask
    archive.archiveFile.get().asFile
}
val graphicsLibModJar = provider {
    val archive = project(":mods:sso-graphicslib").tasks.getByName("jar") as AbstractArchiveTask
    archive.archiveFile.get().asFile
}
val fwLibModJar = provider {
    val archive = project(":mods:sso-fwlib").tasks.getByName("jar") as AbstractArchiveTask
    archive.archiveFile.get().asFile
}
val magicLibModJar = provider {
    val archive = project(":mods:sso-magiclib").tasks.getByName("jar") as AbstractArchiveTask
    archive.archiveFile.get().asFile
}

val targetKeySummary = targets.joinToString(",") { "${it["abi"]}:${it["version"]}" }

for (flavor in flavors) {
    val obf = flavor == "obf"
    val suffix = flavor.replaceFirstChar(Char::uppercase)
    val lockFile = sources.resolve(if (obf) "libraries-obf.lock" else "libraries.lock")
    val libraries = lockFile.readLines().map { it.split(' ') }
    val locked = lockedLibraries(flavor, libraries)
    val devPayload = moduleArchive("sso-app", "standalonePayload")
    val devHost = moduleArchive("sso-host-standalone", "jar")
    val agentTask = if (obf) "obfJar" else "jar"
    val agent = moduleArchive("sso-standalone", agentTask)
    val symbols = if (obf) "sso-obf" else "sso-remap"
    val symbolJar = moduleArchive(symbols, "jar")
    val launcherClasspath = configurations.create("standalone${suffix}LauncherLibraries") {
        isCanBeResolved = true
        isCanBeConsumed = false
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
            attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
            attribute(
                org.gradle.api.attributes.java.TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
                objects.named(org.gradle.api.attributes.java.TargetJvmEnvironment.STANDARD_JVM),
            )
        }
    }.also { config ->
        dependencies.add(config.name, project(":modules:common:sso-util"))
        if (!obf) {
            dependencies.add(config.name, project(":modules:platform:sso-remap"))
        }
        val gsonCoord = libraries.first { it[0] == "lib" && it[1].startsWith("com.google.code.gson:gson:") }[1]
        dependencies.add(config.name, "$gsonCoord@jar")
    }

    val stageTasks = listOf("linux", "windows").associateWith { platform ->
        val windows = platform == "windows"
        val platformCap = platform.replaceFirstChar(Char::uppercase)
        val output = base.map { it.dir("$platform/$flavor") }
        val runtimeLibsListFile = base.map { it.file("prepared/manifests/$platform-$flavor/ssoptimizer-runtime-libs.list") }

        val runtimeLibNamesProvider = provider {
            val names = mutableListOf<String>()
            if (!obf) {
                names += devHost.get().name
            }
            names += utilJar.get().name
            names += strideJar.get().name
            names += flare2dJar.get().name
            names += flare2dGlBridgeJar.get().name
            names += symbolJar.get().name
            names += patchedRfb.get().asFile.name
            names += locked.getValue("lib").files.map { it.name }.filter { it != rfbName }
            names += lwjglNatives.getValue(platform).files.map { it.name }
            names.distinct().sorted()
        }
        val runtimeGameLibNamesProvider = provider {
            (locked.getValue("game-lib").files.map { it.name } + ssoJsonJar.get().name).distinct().sorted()
        }
        val runtimeLibsTextProvider = provider {
            buildString {
                for (name in runtimeLibNamesProvider.get()) {
                    append("lib ").append(name).append('\n')
                }
                for (name in runtimeGameLibNamesProvider.get()) {
                    append("game-lib ").append(name).append('\n')
                }
            }
        }
        val agentClassPathProvider = provider {
            val stagedLibs = runtimeLibNamesProvider.get().toSet()
            val resolvedLauncherNames = launcherClasspath.files.map { it.name }.distinct().sorted()
            val missingInStaged = resolvedLauncherNames.filter { it !in stagedLibs }
            check(missingInStaged.isEmpty()) {
                "Standalone agent ($platform/$flavor) 的启动器依赖未全部收录进 lib/ 白名单：$missingInStaged"
            }
            val expectedUtil = utilJar.get().name
            check(expectedUtil in resolvedLauncherNames) {
                "Standalone agent ($platform/$flavor) 的 Class-Path 缺少 $expectedUtil，实际解析：$resolvedLauncherNames"
            }
            check(resolvedLauncherNames.any { it.startsWith("gson-") }) {
                "Standalone agent ($platform/$flavor) 的 Class-Path 缺少 gson，实际解析：$resolvedLauncherNames"
            }
            if (!obf) {
                val expectedRemap = symbolJar.get().name
                check(expectedRemap in resolvedLauncherNames) {
                    "Standalone agent ($platform/$flavor) 的 Class-Path 缺少 $expectedRemap，实际解析：$resolvedLauncherNames"
                }
            }
            resolvedLauncherNames.joinToString(" ") { "lib/$it" }
        }

        val writeRuntimeLibsManifest = tasks.register("writeStandaloneRuntimeLibs$platformCap$suffix") {
            dependsOn(
                patchRfb,
                ":modules:common:sso-util:jar",
                ":modules:common:sso-json:jar",
                ":modules:common:stride:jar",
                ":modules:common:flare2d:jar",
                ":modules:common:flare2d-glbridge:jar",
                ":modules:platform:$symbols:jar",
            )
            if (!obf) {
                dependsOn(":modules:platform:sso-host-standalone:jar")
            }
            inputs.file(lockFile)
            inputs.property("runtimeLibsText", runtimeLibsTextProvider)
            outputs.file(runtimeLibsListFile)
            doLast {
                val outFile = runtimeLibsListFile.get().asFile
                outFile.parentFile.mkdirs()
                outFile.writeText(runtimeLibsTextProvider.get(), Charsets.UTF_8)
            }
        }

        val packagedAgent = tasks.register<Jar>("packageStandaloneAgent$platformCap$suffix") {
            dependsOn(
                ":modules:platform:sso-standalone:$agentTask",
                writeRuntimeLibsManifest,
            )
            archiveBaseName.set("agent-$platform-$flavor")
            archiveVersion.set("")
            destinationDirectory.set(base.map { it.dir("prepared/agents") })
            isReproducibleFileOrder = true
            isPreserveFileTimestamps = false
            duplicatesStrategy = DuplicatesStrategy.FAIL
            inputs.property("versionId", versionId)
            inputs.property("agentClassPath", agentClassPathProvider)
            inputs.files(launcherClasspath)
            from(agent.map { zipTree(it) }) {
                exclude("META-INF/MANIFEST.MF")
            }
            from(writeRuntimeLibsManifest) {
                into("META-INF")
            }
            doFirst {
                manifest.attributes(
                    "Main-Class" to "ssoptimizer.standalone.launch.Main",
                    "SSOptimizer-Namespace" to if (obf) "obf" else "named",
                    "Implementation-Version" to versionId,
                    "Class-Path" to agentClassPathProvider.get(),
                )
            }
        }

        tasks.register<Sync>("stageStandalone$platformCap$suffix") {
            group = "distribution"
            description = "准备 Standalone $platform ($flavor) 多版本运行目录"
            dependsOn(
                patchRfb,
                packagedAgent,
                ":modules:common:sso-util:jar",
                ":modules:common:sso-json:jar",
                ":modules:common:stride:jar",
                ":modules:common:flare2d:jar",
                ":modules:common:flare2d-glbridge:jar",
                ":modules:platform:sso-standalone:$agentTask",
                ":modules:platform:$symbols:jar",
                ":mods:sso-graphicslib:jar",
                ":mods:sso-fwlib:jar",
                ":mods:sso-magiclib:jar",
            )
            if (obf) {
                dependsOn(":reobfRelease")
            } else {
                dependsOn(prepareMapping, ":modules:platform:sso-app:standalonePayload", ":modules:platform:sso-host-standalone:jar")
            }
            inputs.files(lockFile, helper)
            inputs.property("versionId", versionId)
            inputs.property("platform", platform)
            inputs.property("gameTargets", targetKeySummary)
            if (!obf) {
                inputs.property("allowSubsetDev", allowSubsetDevProvider)
                inputs.property(
                    "targetSubsetFlags",
                    provider {
                        targets.joinToString(",") { entry ->
                            @Suppress("UNCHECKED_CAST")
                            val subset = (entry["isSubset"] as Provider<Boolean>).get()
                            "${entry["abi"]}:$subset"
                        }
                    },
                )
            }
            into(output)
            duplicatesStrategy = DuplicatesStrategy.FAIL
            preserve {
                include("ssoptimizer/work", "ssoptimizer/work/**", "ssoptimizer/runtime", "ssoptimizer/runtime/**")
            }

            if (windows) {
                val crlf = mapOf(
                    "eol" to FixCrLfFilter.CrLf.newInstance("crlf"),
                    "eof" to FixCrLfFilter.AddAsisRemove.newInstance("remove"),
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
                    "eof" to FixCrLfFilter.AddAsisRemove.newInstance("remove"),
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

            if (obf) {
                for (targetEntry in targets) {
                    val targetAbi = targetEntry["abi"] as String
                    val targetVersion = targetEntry["version"] as String
                    val reobfDir = layout.buildDirectory.dir("reobf/$targetAbi")
                    from(reobfDir.map { it.file("payload.jar").asFile }) {
                        into("ssoptimizer/targets/$targetVersion")
                        rename { "payload.jar" }
                    }
                    from(reobfDir.map { it.file("host.jar").asFile }) {
                        into("ssoptimizer/targets/$targetVersion")
                        rename { "sso-host-standalone-obf.jar" }
                    }
                    from(reobfDir.map { it.file("compiler-directives.json").asFile }) {
                        into("ssoptimizer/targets/$targetVersion")
                        rename { "compiler-directives.json" }
                    }
                }
            } else {
                from(devPayload) {
                    into("ssoptimizer")
                    rename { "payload.jar" }
                }
                from(devHost) { into("ssoptimizer/lib") }
                for ((_, mapOut) in preparedMappingsByVersion) {
                    from(mapOut) { into("ssoptimizer/mappings") }
                }
            }

            from(packagedAgent) {
                into("ssoptimizer")
                rename { "agent.jar" }
            }
            from(utilJar) { into("ssoptimizer/lib") }
            from(ssoJsonJar) { into("ssoptimizer/game-lib") }
            from(strideJar) { into("ssoptimizer/lib") }
            from(flare2dJar) { into("ssoptimizer/lib") }
            from(flare2dGlBridgeJar) { into("ssoptimizer/lib") }
            from(symbolJar) { into("ssoptimizer/lib") }
            from(graphicsLibModJar) {
                into("ssoptimizer/mods")
                rename { "SSOptimizer-GraphicsLib.jar" }
            }
            from(fwLibModJar) {
                into("ssoptimizer/mods")
                rename { "SSOptimizer-FWLib.jar" }
            }
            from(magicLibModJar) {
                into("ssoptimizer/mods")
                rename { "SSOptimizer-MagicLib.jar" }
            }
            from(rootProject.file("game-fonts/ttf")) {
                into("ssoptimizer/fonts")
                include("*.ttf", "MiSans-LICENSE.txt")
            }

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
                val sub = project(path)
                val crossWindows = windows && isLinuxHost
                dependsOn("${sub.path}:" + if (crossWindows) "linkWindowsCrossSharedLibrary" else "assembleRelease")
                val nativeFile = sub.layout.buildDirectory.file(
                    when {
                        crossWindows -> "lib/main/windows-cross/ssoptimizer_$module.dll"
                        windows -> "lib/main/release/ssoptimizer_$module.dll"
                        else -> "lib/main/release/libssoptimizer_$module.so"
                    },
                )
                from(nativeFile) { into("ssoptimizer/native/$platform") }
            }
            from(
                provider {
                    nativeModules.values.flatMap { path ->
                        val ext = project(path).extensions.extraProperties
                        val key = if (windows) "windowsRuntimeDlls" else "linuxRuntimeSharedLibs"
                        @Suppress("UNCHECKED_CAST")
                        (ext[key] as Provider<List<File>>).get()
                    }.distinct()
                },
            ) { into("ssoptimizer/native/$platform") }

            doFirst {
                if (!windows && isWindowsHost) {
                    throw GradleException("Linux 原生库与 Linux Standalone 运行目录需要在 Linux 主机上构建。")
                }
                if (!obf) {
                    for (targetEntry in targets) {
                        val targetAbi = targetEntry["abi"] as String
                        val targetVersion = targetEntry["version"] as String
                        val shortId = targetEntry["shortId"] as String

                        @Suppress("UNCHECKED_CAST")
                        val tMap = (targetEntry["mappingFile"] as Provider<File>).get()

                        @Suppress("UNCHECKED_CAST")
                        val tSubset = (targetEntry["isSubset"] as Provider<Boolean>).get()
                        ensureTargetDevMappingAllowed(targetVersion, targetAbi, shortId, tMap, tSubset)
                    }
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
