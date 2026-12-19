package sso

import org.gradle.api.Project
import java.io.File

/**
 * 解析并校验 Windows 原生库构建与 Linux 到 Windows 交叉编译所需的工具链、JNI 头文件与 vcpkg 依赖。
 *
 * 配置优先级统一为：Gradle {@code -P} 属性 > 环境变量 > 根目录 {@code local.properties} > 本机常见路径自动探测。
 */
object WindowsCrossToolchain {
    data class Resolved(
        val isWindowsHost: Boolean,
        val toolchainBinDir: File?,
        val cc: String,
        val cxx: String,
        val rc: String,
        val pathEnv: String,
        val jniIncludeDir: File,
        val jniPlatformIncludeDir: File,
        val usesPreparedWindowsJdk: Boolean,
        val vcpkgRoot: File?,
        val triplet: String,
        val libpngRoot: File?,
        val freetypeRoot: File?
    ) {
        val libpngCompilerArgs: List<String> = includeDirArgs(libpngRoot, isWindowsHost)
        val freetypeCompilerArgs: List<String> = includeDirArgs(freetypeRoot, isWindowsHost)

        val libpngLinkerArgs: List<String> = listOfNotNull(
            resolveLibrary(
                libpngRoot,
                "libpng16.lib", "png.lib", "libpng.lib",
                "libpng16.a", "libpng.a", "libpng16.dll.a", "libpng.dll.a"
            )
        )

        val freetypeLinkerArgs: List<String> = listOfNotNull(
            resolveLibrary(
                freetypeRoot,
                "freetype.lib", "freetyped.lib",
                "libfreetype.a", "libfreetype.dll.a"
            )
        )

        private val dependencyRoot: File? = libpngRoot ?: freetypeRoot

        val zlibLinkerArgs: List<String> = listOfNotNull(
            resolveLibrary(dependencyRoot, "libzlib.a", "zlib.lib", "zlib1.lib", "libz.a")
        )

        val bzip2LinkerArgs: List<String> = listOfNotNull(
            resolveLibrary(dependencyRoot, "libbz2.a", "bz2.lib", "libbz2.lib")
        )

        val brotliLinkerArgs: List<String> = listOfNotNull(
            resolveLibrary(dependencyRoot, "libbrotlidec.a", "brotlidec.lib"),
            resolveLibrary(dependencyRoot, "libbrotlicommon.a", "brotlicommon.lib")
        )

        val hasLibpng: Boolean = libpngLinkerArgs.isNotEmpty() || libpngCompilerArgs.isNotEmpty()
        val hasFreetype: Boolean = freetypeLinkerArgs.isNotEmpty() || freetypeCompilerArgs.isNotEmpty()

        /** FreeType 静态库（如 vcpkg x64-mingw-static）启用了 PNG 字形支持，链接阶段需要传递依赖 libpng。 */
        val freetypeNeedsLibpng: Boolean = freetypeLinkerArgs.any { it.endsWith(".a") }

        fun runtimeDlls(enableLibpng: Boolean, enableFreetype: Boolean): List<File> {
            val found = LinkedHashSet<File>()
            if (enableLibpng) {
                collectDlls(libpngRoot, listOf("libpng16.dll", "zlib1.dll"), found)
            }
            if (enableFreetype) {
                collectDlls(
                    freetypeRoot,
                    listOf("freetype.dll", "libpng16.dll", "zlib1.dll", "bz2.dll", "brotlidec.dll", "brotlicommon.dll"),
                    found
                )
            }
            return found.toList()
        }

        fun environment(): Map<String, String> = mapOf(
            "PATH" to pathEnv,
            "CC" to cc,
            "CXX" to cxx,
            "RC" to rc
        )

        fun isCxxAvailable(): Boolean = isExecutableAvailable(cxx, pathEnv)

        fun hasValidJniHeaders(): Boolean = File(jniPlatformIncludeDir, "jni_md.h").isFile

        fun validateForCrossCompile(enableLibpng: Boolean, enableFreetype: Boolean) {
            val missing = mutableListOf<String>()
            if (!isCxxAvailable()) {
                missing.add(
                    "未找到可用的 MinGW C++ 交叉编译器 ($cxx)，请在 local.properties 中配置 " +
                        "ssoptimizer.native.windows.toolchainBinDir=<llvm-mingw/bin 目录>"
                )
            }
            if (!hasValidJniHeaders()) {
                missing.add(
                    "未找到 Windows JNI 头文件 jni_md.h（当前目录：${jniPlatformIncludeDir.absolutePath}），" +
                        "可配置 ssoptimizer.native.windows.jniPlatformIncludeDir 或先执行 :prepareStandaloneWindowsJdk"
                )
            }
            val needLibpng = enableLibpng || (enableFreetype && freetypeNeedsLibpng)
            if (needLibpng && libpngLinkerArgs.isEmpty()) {
                missing.add(
                    "未找到 Windows libpng 库（triplet=$triplet，vcpkgRoot=${vcpkgRoot?.absolutePath ?: "<未配置>"}），" +
                        "请在 local.properties 中配置 ssoptimizer.native.windows.vcpkgRoot 或 ssoptimizer.native.windows.libpng.root"
                )
            }
            if (enableFreetype && freetypeLinkerArgs.isEmpty()) {
                missing.add(
                    "未找到 Windows freetype 库（triplet=$triplet，vcpkgRoot=${vcpkgRoot?.absolutePath ?: "<未配置>"}），" +
                        "请在 local.properties 中配置 ssoptimizer.native.windows.vcpkgRoot 或 ssoptimizer.native.windows.freetype.root"
                )
            }
            if (missing.isNotEmpty()) {
                val summary = missing.joinToString("\n  - ", prefix = "Windows 交叉编译环境不完整：\n  - ")
                throw IllegalStateException(summary)
            }
        }

        fun diagnosticLines(): List<String> = listOf(
            "Win Cross CXX : $cxx (available=${isCxxAvailable()})",
            "Win32 JNI Dir : ${jniPlatformIncludeDir.absolutePath} (ready=${hasValidJniHeaders()}, preparedJdk=$usesPreparedWindowsJdk)",
            "Win vcpkg     : ${vcpkgRoot?.absolutePath ?: "<未配置>"} (triplet=$triplet, libpng=$hasLibpng, freetype=$hasFreetype)"
        )
    }

    fun resolve(project: Project, isWindowsHost: Boolean, jdkHome: File): Resolved {
        val rootDir = project.rootDir
        val processPath = project.providers.environmentVariable("PATH").orNull ?: ""

        val explicitToolchainBin = resolveOptionalDir(
            project,
            listOf("ssoptimizer.native.windows.toolchainBinDir"),
            listOf("SSOPTIMIZER_NATIVE_WINDOWS_TOOLCHAIN_BIN")
        )
        val rawCc = LocalProperties.resolve(
            project,
            listOf("ssoptimizer.native.windows.cc"),
            listOf("CC")
        ) ?: "x86_64-w64-mingw32-gcc"
        val rawCxx = LocalProperties.resolve(
            project,
            listOf("ssoptimizer.native.windows.cxx"),
            listOf("CXX")
        ) ?: "x86_64-w64-mingw32-g++"
        val rawRc = LocalProperties.resolve(
            project,
            listOf("ssoptimizer.native.windows.rc"),
            listOf("RC")
        ) ?: "x86_64-w64-mingw32-windres"

        val detectedToolchainBin = if (explicitToolchainBin != null || isWindowsHost) {
            explicitToolchainBin
        } else if (isExecutableAvailable(rawCxx, processPath)) {
            null
        } else {
            detectMingwToolchainBin(rawCxx)
        }

        val pathEnv = prependToPath(detectedToolchainBin?.absolutePath, processPath)
        val cc = resolveCommand(rawCc, detectedToolchainBin)
        val cxx = resolveCommand(rawCxx, detectedToolchainBin)
        val rc = resolveCommand(rawRc, detectedToolchainBin)

        val defaultTriplet = if (isWindowsHost) "x64-windows" else "x64-mingw-static"
        val triplet = LocalProperties.resolve(
            project,
            listOf("ssoptimizer.native.windows.triplet"),
            listOf("VCPKG_DEFAULT_TRIPLET")
        ) ?: defaultTriplet

        val explicitVcpkgRoot = resolveOptionalDir(
            project,
            listOf("ssoptimizer.native.windows.vcpkgRoot"),
            listOf("VCPKG_ROOT")
        )
        val vcpkgRoot = explicitVcpkgRoot ?: detectVcpkgRoot(triplet)

        val libpngRoot = resolvePackageRoot(project, "libpng", vcpkgRoot, triplet)
        val freetypeRoot = resolvePackageRoot(project, "freetype", vcpkgRoot, triplet)

        val explicitJniDir = resolveOptionalDir(
            project,
            listOf("ssoptimizer.native.windows.jniPlatformIncludeDir"),
            listOf("SSOPTIMIZER_NATIVE_WINDOWS_JNI_PLATFORM_INCLUDE")
        )
        val preparedJniRoot = File(rootDir, "build/standalone/prepared/runtime/include")
        val preparedJniPlatformDir = File(preparedJniRoot, "win32")
        val hostJniRoot = File(jdkHome, "include")
        val (jniRoot, jniPlatformDir, usesPreparedJdk) = when {
            explicitJniDir != null -> {
                val pairedRoot = explicitJniDir.parentFile?.takeIf { File(it, "jni.h").isFile } ?: hostJniRoot
                Triple(pairedRoot, explicitJniDir, false)
            }
            isWindowsHost -> Triple(hostJniRoot, File(hostJniRoot, "win32"), false)
            else -> Triple(preparedJniRoot, preparedJniPlatformDir, true)
        }

        return Resolved(
            isWindowsHost = isWindowsHost,
            toolchainBinDir = detectedToolchainBin,
            cc = cc,
            cxx = cxx,
            rc = rc,
            pathEnv = pathEnv,
            jniIncludeDir = jniRoot,
            jniPlatformIncludeDir = jniPlatformDir,
            usesPreparedWindowsJdk = usesPreparedJdk,
            vcpkgRoot = vcpkgRoot,
            triplet = triplet,
            libpngRoot = libpngRoot,
            freetypeRoot = freetypeRoot
        )
    }

    private fun resolveOptionalDir(
        project: Project,
        gradleProps: List<String>,
        envVars: List<String>
    ): File? {
        val raw = LocalProperties.resolve(project, gradleProps, envVars) ?: return null
        return LocalProperties.resolvePath(project.rootDir, raw)
    }

    private fun resolvePackageRoot(
        project: Project,
        packageName: String,
        vcpkgRoot: File?,
        triplet: String
    ): File? {
        val explicit = resolveOptionalDir(
            project,
            listOf("ssoptimizer.native.windows.$packageName.root"),
            listOf("SSOPTIMIZER_NATIVE_${packageName.uppercase()}_ROOT")
        )
        if (explicit != null && explicit.isDirectory) {
            return explicit
        }
        val installed = vcpkgRoot?.resolve("installed")?.resolve(triplet)
        return installed?.takeIf { it.isDirectory }
    }

    private fun detectMingwToolchainBin(cxxCommand: String): File? {
        if (File(cxxCommand).isAbsolute) {
            return null
        }
        val home = File(System.getProperty("user.home"))
        val searchParents = listOf(
            File(home, ".local/opt"),
            File("/opt")
        )
        for (parent in searchParents) {
            if (!parent.isDirectory) continue
            val candidates = parent.listFiles { file ->
                file.isDirectory && file.name.startsWith("llvm-mingw")
            }?.sortedByDescending { it.name } ?: continue
            for (dir in candidates) {
                val binDir = File(dir, "bin")
                val exe = File(binDir, cxxCommand)
                if (exe.isFile && exe.canExecute()) {
                    return binDir
                }
            }
        }
        return null
    }

    private fun detectVcpkgRoot(triplet: String): File? {
        val home = File(System.getProperty("user.home"))
        val candidates = listOf(
            File(home, ".local/opt/vcpkg"),
            File(home, "vcpkg"),
            File("/opt/vcpkg")
        )
        return candidates.firstOrNull { dir ->
            File(dir, "installed/$triplet").isDirectory
        }
    }

    private fun prependToPath(binDir: String?, basePath: String): String {
        if (binDir.isNullOrBlank()) return basePath
        return if (basePath.isBlank()) binDir else "$binDir${File.pathSeparator}$basePath"
    }

    private fun resolveCommand(command: String, binDir: File?): String {
        val file = File(command)
        if (file.isAbsolute || binDir == null) {
            return command
        }
        return File(binDir, command).absolutePath
    }

    private fun isExecutableAvailable(command: String, pathEnv: String): Boolean {
        val direct = File(command)
        if (direct.isAbsolute || command.contains(File.separatorChar)) {
            return direct.isFile && direct.canExecute()
        }
        for (entry in pathEnv.split(File.pathSeparatorChar)) {
            if (entry.isBlank()) continue
            val candidate = File(entry, command)
            if (candidate.isFile && candidate.canExecute()) {
                return true
            }
        }
        return false
    }

    private fun includeDirArgs(root: File?, msvcStyle: Boolean): List<String> {
        if (root == null) return emptyList()
        val includeDir = root.resolve("include")
        if (!includeDir.isDirectory) return emptyList()
        val prefix = if (msvcStyle) "/I" else "-I"
        return listOf("$prefix${includeDir.absolutePath}")
    }

    private fun resolveLibrary(root: File?, vararg candidates: String): String? {
        if (root == null) return null
        val candidateDirs = listOf(root.resolve("lib"), root.resolve("debug/lib"))
        for (dir in candidateDirs) {
            if (!dir.isDirectory) continue
            for (name in candidates) {
                val file = dir.resolve(name)
                if (file.isFile) {
                    return file.absolutePath
                }
            }
        }
        return null
    }

    private fun collectDlls(root: File?, names: List<String>, out: MutableSet<File>) {
        if (root == null) return
        val binDir = root.resolve("bin")
        if (!binDir.isDirectory) return
        for (name in names) {
            val candidate = binDir.resolve(name)
            if (candidate.isFile) {
                out.add(candidate)
            }
        }
    }
}
