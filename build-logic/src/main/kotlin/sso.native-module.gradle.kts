import org.gradle.language.cpp.tasks.CppCompile
import org.gradle.nativeplatform.Linkage
import org.gradle.nativeplatform.tasks.LinkSharedLibrary
import sso.SsoNativeExtension
import sso.WindowsCrossToolchain
import java.io.ByteArrayOutputStream
import java.io.File

plugins {
    `cpp-library`
}

val ssoNative = extensions.create("ssoNative", SsoNativeExtension::class.java)
ssoNative.moduleName.convention("module")
ssoNative.libpng.convention(false)
ssoNative.freetype.convention(false)
ssoNative.x11.convention(false)
ssoNative.windowsSystemLibs.convention(emptyList())
ssoNative.linuxSystemLibs.convention(emptyList())

val hostOs = System.getProperty("os.name", "").lowercase()
val isWindowsHost = hostOs.contains("win")
val isLinuxHost = hostOs.contains("linux")
val requestedNativeTarget = providers.gradleProperty("ssoptimizer.native.target")
    .orElse(providers.gradleProperty("starsector.platform"))
    .orNull?.lowercase()

val javaHome = file(System.getProperty("java.home"))
val jdkHome = if (javaHome.resolve("include").exists()) {
    javaHome
} else {
    javaHome.parentFile ?: javaHome
}
val jniIncludeDir = jdkHome.resolve("include")
val hostJniPlatformIncludeDir = jniIncludeDir.resolve(if (isWindowsHost) "win32" else "linux")
val winToolchain = WindowsCrossToolchain.resolve(project, isWindowsHost, jdkHome)

fun runCommand(workingDir: File, environment: Map<String, String>, command: List<String>) {
    val process = ProcessBuilder(command)
        .directory(workingDir)
        .redirectErrorStream(true)
        .apply {
            this.environment().putAll(environment)
        }
        .start()

    val output = process.inputStream.bufferedReader().use { it.readText() }
    val exitCode = process.waitFor()
    if (output.isNotBlank()) {
        logger.lifecycle(output.trimEnd())
    }
    if (exitCode != 0) {
        throw GradleException("命令执行失败 (exitCode=$exitCode): ${command.joinToString(" ")}")
    }
}

fun runPkgConfig(required: Boolean, vararg args: String): List<String> {
    val command = listOf("pkg-config", *args)
    val output = ByteArrayOutputStream()
    val process = try {
        ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
    } catch (exception: Exception) {
        if (required) {
            throw GradleException(
                "pkg-config 启动失败：命令=${command.joinToString(" ")}，退出码=不可用（进程未启动），输出=${exception.message ?: exception.javaClass.name}",
                exception
            )
        }
        return emptyList()
    }

    process.inputStream.use { it.copyTo(output) }
    val exitCode = process.waitFor()
    val processOutput = output.toString()
    if (exitCode != 0) {
        if (required) {
            throw GradleException(
                "pkg-config 执行失败：命令=${command.joinToString(" ")}，退出码=$exitCode，输出=${processOutput.trim().ifEmpty { "<无>" }}"
            )
        }
        return emptyList()
    }

    return processOutput
        .trim()
        .split(Regex("\\s+"))
        .filter { it.isNotBlank() }
}

val libpngCompilerArgs by lazy { runPkgConfig(ssoNative.libpng.get(), "--cflags", "libpng") }
val libpngLinkerArgs by lazy { runPkgConfig(ssoNative.libpng.get(), "--libs", "libpng") }
val hasLibpng by lazy { libpngLinkerArgs.isNotEmpty() }
val freetypeCompilerArgs by lazy { runPkgConfig(ssoNative.freetype.get(), "--cflags", "freetype2") }
val freetypeLinkerArgs by lazy { runPkgConfig(ssoNative.freetype.get(), "--libs", "freetype2") }
val hasFreetype by lazy { freetypeLinkerArgs.isNotEmpty() }
val x11CompilerArgs by lazy { runPkgConfig(ssoNative.x11.get(), "--cflags", "x11") }
val x11LinkerArgs by lazy { runPkgConfig(ssoNative.x11.get(), "--libs", "x11") }
val hasX11 by lazy { x11LinkerArgs.isNotEmpty() }

val moduleHeaderDirs = listOf(file("src/main/headers")).filter { it.exists() }
val generatedHeaderDir = rootProject.layout.projectDirectory.dir("native-headers/generated")
val nativeHeaderDirs = moduleHeaderDirs + listOf(generatedHeaderDir.asFile)

fun resolveLinuxRuntimeSharedLibs(): List<File> {
    if (!isLinuxHost) return emptyList()
    val libDirs = mutableSetOf<File>()
    val allLinkerArgs = mutableListOf<String>()
    if (ssoNative.libpng.getOrElse(false)) allLinkerArgs.addAll(libpngLinkerArgs)
    if (ssoNative.freetype.getOrElse(false)) allLinkerArgs.addAll(freetypeLinkerArgs)
    for (arg in allLinkerArgs) {
        if (arg.startsWith("-L")) {
            val dir = file(arg.removePrefix("-L"))
            if (dir.isDirectory) libDirs.add(dir)
        }
    }
    val libNames = allLinkerArgs.filter { it.startsWith("-l") }.map { it.removePrefix("-l") }.distinct()
    val found = mutableSetOf<File>()
    for (dir in libDirs) {
        for (name in libNames) {
            dir.listFiles()?.filter { f ->
                f.name == "lib$name.so" || f.name.startsWith("lib$name.so.")
            }?.forEach { found.add(it) }
        }
    }
    return found.toList()
}

// ssoNative 在模块脚本中配置，两套平台的运行时依赖收集均延迟求值并互相隔离。
afterEvaluate {
    extra["windowsRuntimeDlls"] = providers.provider {
        winToolchain.runtimeDlls(
            ssoNative.libpng.getOrElse(false),
            ssoNative.freetype.getOrElse(false)
        )
    }
    extra["linuxRuntimeSharedLibs"] = providers.provider { resolveLinuxRuntimeSharedLibs() }
}

// Gradle cpp-library 始终面向当前宿主操作系统；Linux 交叉编译 Windows 由独立任务负责，互不干扰。
library {
    targetMachines.set(listOf(if (isWindowsHost) machines.windows.x86_64 else machines.linux.x86_64))
    linkage.set(listOf(Linkage.SHARED))
    baseName.set(providers.provider { "ssoptimizer_${ssoNative.moduleName.get()}" })

    privateHeaders.from(nativeHeaderDirs)
}

tasks.withType<CppCompile>().configureEach {
    dependsOn(":modules:platform:sso-app:compileJava")
    val enableLibpng = ssoNative.libpng.get()
    val enableFreetype = ssoNative.freetype.get()
    val enableX11 = ssoNative.x11.get()
    if (isWindowsHost) {
        doFirst {
            winToolchain.validateForWindowsHost(
                enableLibpng = enableLibpng,
                enableFreetype = enableFreetype
            )
        }
        compilerArgs.addAll(
            listOf(
                "/std:c++20",
                "/O2",
                "/Gy",
                "/EHsc",
                "/permissive-",
                "/DWIN32_LEAN_AND_MEAN",
                "/DNOMINMAX",
                "/D_CRT_SECURE_NO_WARNINGS",
                "/I${jniIncludeDir.absolutePath}",
                "/I${winToolchain.jniPlatformIncludeDir.absolutePath}"
            )
        )
        if (winToolchain.usesStaticCrt) {
            // 与 vcpkg x64-windows-static 的 lib/ 静态发布版 CRT 保持一致，避免 Debug/Release 变体产生 LNK2038 或依赖 VCRUNTIME140.dll。
            compilerArgs.add("/MT")
        }
        if (enableLibpng) {
            compilerArgs.addAll(winToolchain.libpngCompilerArgs)
            if (winToolchain.hasLibpng) {
                compilerArgs.add("/DSSOPTIMIZER_HAVE_LIBPNG=1")
            }
        }
        if (enableFreetype) {
            compilerArgs.addAll(winToolchain.freetypeCompilerArgs)
            if (winToolchain.hasFreetype) {
                compilerArgs.add("/DSSOPTIMIZER_HAVE_FREETYPE=1")
            }
        }
    } else {
        compilerArgs.addAll(
            listOf(
                "-std=c++20",
                "-O3",
                "-fno-math-errno",
                "-fno-trapping-math",
                "-fPIC",
                "-I${jniIncludeDir.absolutePath}",
                "-I${hostJniPlatformIncludeDir.absolutePath}"
            )
        )
        if (enableLibpng) {
            compilerArgs.addAll(libpngCompilerArgs)
            if (hasLibpng) {
                compilerArgs.add("-DSSOPTIMIZER_HAVE_LIBPNG=1")
            }
        }
        if (enableFreetype) {
            compilerArgs.addAll(freetypeCompilerArgs)
            if (hasFreetype) {
                compilerArgs.add("-DSSOPTIMIZER_HAVE_FREETYPE=1")
            }
        }
        if (enableX11) {
            compilerArgs.addAll(x11CompilerArgs)
            if (hasX11) {
                compilerArgs.add("-DSSOPTIMIZER_HAVE_X11=1")
            }
        }
    }
}

tasks.withType<LinkSharedLibrary>().configureEach {
    val enableLibpng = ssoNative.libpng.get()
    val enableFreetype = ssoNative.freetype.get()
    val enableX11 = ssoNative.x11.get()
    val windowsSystemLibs = ssoNative.windowsSystemLibs.getOrElse(emptyList())
    val linuxSystemLibs = ssoNative.linuxSystemLibs.getOrElse(emptyList())
    if (isWindowsHost) {
        val isDebugVariant = name.contains("Debug", ignoreCase = true)
        doFirst {
            winToolchain.validateForWindowsHost(
                enableLibpng = enableLibpng,
                enableFreetype = enableFreetype
            )
        }
        if (!isDebugVariant) {
            linkerArgs.addAll(listOf("/OPT:REF", "/OPT:ICF"))
        }
        linkerArgs.addAll(windowsSystemLibs.map { "$it.lib" })
        linkerArgs.addAll(winToolchain.resolveThirdPartyLinkerArgs(enableLibpng, enableFreetype))
    } else {
        linkerArgs.addAll(linuxSystemLibs.map { "-l$it" })
        linkerArgs.addAll(providers.provider { if (enableLibpng) libpngLinkerArgs else emptyList() })
        linkerArgs.addAll(providers.provider { if (enableFreetype) freetypeLinkerArgs else emptyList() })
        linkerArgs.addAll(providers.provider { if (enableX11) x11LinkerArgs else emptyList() })
        // RPATH 指向 $ORIGIN：随模组部署的 .so 依赖运行时按同目录解析。
        linkerArgs.addAll(listOf("-Wl,-rpath,\$ORIGIN"))
    }
}

if (isLinuxHost) {
    val windowsCrossOutputFile = layout.buildDirectory.file(
        providers.provider { "lib/main/windows-cross/ssoptimizer_${ssoNative.moduleName.get()}.dll" }
    )
    val windowsCrossObjectDir = layout.buildDirectory.dir("tmp/windows-cross/obj")
    val windowsCrossSources = fileTree("src/main/cpp") {
        include("**/*.cpp")
    }.files.sortedBy { it.absolutePath }

    val compileWindowsCrossObjects = tasks.register("compileWindowsCrossObjects") {
        group = "build"
        description = "在 Linux 主机上使用 MinGW 交叉工具链编译 Windows 原生目标文件"
        dependsOn(":modules:platform:sso-app:compileJava")
        if (winToolchain.usesPreparedWindowsJdk) {
            dependsOn(":prepareStandaloneWindowsJdk")
        }

        val compilerArgs = providers.provider {
            val commonArgs = mutableListOf(
                "-std=c++20",
                "-O3",
                "-fno-math-errno",
                "-fno-trapping-math",
                "-DWIN32_LEAN_AND_MEAN",
                "-DNOMINMAX",
                "-D_CRT_SECURE_NO_WARNINGS",
                "-I${winToolchain.jniIncludeDir.absolutePath}",
                "-I${winToolchain.jniPlatformIncludeDir.absolutePath}"
            )
            nativeHeaderDirs.forEach { headerDir ->
                commonArgs.add("-I${headerDir.absolutePath}")
            }
            if (ssoNative.libpng.get()) {
                commonArgs.addAll(winToolchain.libpngCompilerArgs)
                if (winToolchain.hasLibpng) {
                    commonArgs.add("-DSSOPTIMIZER_HAVE_LIBPNG=1")
                }
            }
            if (ssoNative.freetype.get()) {
                commonArgs.addAll(winToolchain.freetypeCompilerArgs)
                if (winToolchain.hasFreetype) {
                    commonArgs.add("-DSSOPTIMIZER_HAVE_FREETYPE=1")
                }
            }
            commonArgs
        }

        inputs.files(windowsCrossSources)
        inputs.dir(winToolchain.jniIncludeDir)
        inputs.dir(winToolchain.jniPlatformIncludeDir)
        nativeHeaderDirs.forEach { inputs.dir(it) }
        inputs.files(
            providers.provider {
                val dirs = mutableListOf<File>()
                if (ssoNative.libpng.get()) {
                    winToolchain.libpngRoot?.resolve("include")?.takeIf { it.isDirectory }?.let(dirs::add)
                }
                if (ssoNative.freetype.get()) {
                    winToolchain.freetypeRoot?.resolve("include")?.takeIf { it.isDirectory }?.let(dirs::add)
                }
                dirs
            }
        )
        inputs.property("compilerArgs", compilerArgs)
        inputs.property("cxx", winToolchain.cxx)
        outputs.dir(windowsCrossObjectDir)

        doFirst {
            check(windowsCrossSources.isNotEmpty()) { "未找到任何 native C++ 源文件。" }
            winToolchain.validateForCrossCompile(
                enableLibpng = ssoNative.libpng.get(),
                enableFreetype = ssoNative.freetype.get()
            )
            windowsCrossObjectDir.get().asFile.mkdirs()
        }

        doLast {
            val objectDir = windowsCrossObjectDir.get().asFile
            val workingDir = project.projectDir
            val environment = winToolchain.environment()
            val commonArgs = compilerArgs.get()

            windowsCrossSources.forEach { source ->
                val objectFile = objectDir.resolve(source.nameWithoutExtension + ".o")
                runCommand(
                    workingDir,
                    environment,
                    listOf(winToolchain.cxx) + commonArgs + listOf("-c", source.absolutePath, "-o", objectFile.absolutePath)
                )
            }
        }
    }

    val linkWindowsCrossSharedLibrary = tasks.register("linkWindowsCrossSharedLibrary") {
        group = "build"
        description = "在 Linux 主机上使用 MinGW 交叉工具链链接 Windows 动态库"
        dependsOn(compileWindowsCrossObjects)

        val linkedLibraries = providers.provider {
            winToolchain.resolveThirdPartyLinkerArgs(
                enableLibpng = ssoNative.libpng.get(),
                enableFreetype = ssoNative.freetype.get()
            )
        }

        val linkerArgs = providers.provider {
            val outputFile = windowsCrossOutputFile.get().asFile
            val objectFiles = windowsCrossSources.map { source ->
                windowsCrossObjectDir.get().asFile.resolve(source.nameWithoutExtension + ".o").absolutePath
            }
            val argsList = mutableListOf(
                "-shared",
                "-static-libgcc",
                "-static-libstdc++",
                "-o",
                outputFile.absolutePath
            )
            argsList.addAll(objectFiles)
            argsList.addAll(ssoNative.windowsSystemLibs.getOrElse(emptyList()).map { "-l$it" })
            argsList.addAll(linkedLibraries.get())
            argsList
        }

        inputs.dir(windowsCrossObjectDir)
        inputs.files(linkedLibraries.map { list -> list.map(::File) })
        inputs.property("windowsSystemLibs", ssoNative.windowsSystemLibs)
        inputs.property("linkerArgs", linkerArgs)
        inputs.property("cxx", winToolchain.cxx)
        outputs.file(windowsCrossOutputFile)

        doFirst {
            winToolchain.validateForCrossCompile(
                enableLibpng = ssoNative.libpng.get(),
                enableFreetype = ssoNative.freetype.get()
            )
            windowsCrossOutputFile.get().asFile.parentFile.mkdirs()
        }

        doLast {
            runCommand(
                project.projectDir,
                winToolchain.environment(),
                listOf(winToolchain.cxx) + linkerArgs.get()
            )
        }
    }

    if (requestedNativeTarget == "windows") {
        tasks.named("assemble") {
            dependsOn(linkWindowsCrossSharedLibrary)
        }
        tasks.named("build") {
            dependsOn(linkWindowsCrossSharedLibrary)
        }
    }
}
