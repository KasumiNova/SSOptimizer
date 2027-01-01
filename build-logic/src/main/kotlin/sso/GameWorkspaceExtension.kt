package sso

import org.gradle.api.Project
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import java.io.File
import java.util.Locale

internal object GameWorkspaceLayout {
    const val NAMED_MAVEN_GROUP: String = "starsector.named"

    val CORE_JAR_NAMES: List<String> = listOf(
        "starfarer_obf.jar",
        "starfarer.api.jar",
        "fs.common_obf.jar",
        "fs.sound_obf.jar"
    )

    private val CORE_ARTIFACT_IDS: Map<String, String> = mapOf(
        "starfarer_obf.jar" to "starfarer-obf",
        "starfarer.api.jar" to "starfarer-api",
        "fs.common_obf.jar" to "fs-common-obf",
        "fs.sound_obf.jar" to "fs-sound-obf"
    )

    private val CORE_JAR_SET: Set<String> = CORE_JAR_NAMES.toSet()

    fun coreArtifactId(baseNameOrJar: String): String {
        val fileName = if (baseNameOrJar.endsWith(".jar")) baseNameOrJar else "$baseNameOrJar.jar"
        return CORE_ARTIFACT_IDS[fileName]
            ?: throw IllegalArgumentException(
                "未知的核心游戏 JAR：$baseNameOrJar（可选：${CORE_JAR_NAMES.joinToString(", ")}）"
            )
    }

    fun detectCoreDir(candidate: File): File {
        if (File(candidate, "starfarer_obf.jar").isFile) {
            return candidate
        }
        for (sub in listOf("starsector-core", "starfarer-core")) {
            val nested = File(candidate, sub)
            if (nested.isDirectory && File(nested, "starfarer_obf.jar").isFile) {
                return nested
            }
        }
        for (sub in listOf("starsector-core", "starfarer-core")) {
            val nested = File(candidate, sub)
            if (nested.isDirectory) {
                return nested
            }
        }
        return candidate
    }

    fun detectGameRootDir(candidate: File): File {
        val name = candidate.name.lowercase(Locale.ROOT)
        if ((name == "starsector-core" || name == "starfarer-core") &&
            File(candidate, "data/config/settings.json").isFile &&
            candidate.parentFile != null
        ) {
            return candidate.parentFile
        }
        return candidate
    }

    fun filterLibraryJars(coreDir: File?): List<File> {
        if (coreDir == null || !coreDir.isDirectory) {
            return emptyList()
        }
        return coreDir.listFiles()
            .orEmpty()
            .filter { file -> isEligibleGameLibrary(file) }
            .sortedBy { it.name }
    }

    /**
     * 返回游戏核心目录中除 4 个核心 JAR 及源码/文档归档之外的全部原生运行库 JAR，
     * 供 TinyRemapper 重映射与 Vineflower 反编译解析原版字节码依赖。
     */
    fun rawGameLibraryJars(coreDir: File?): List<File> {
        if (coreDir == null || !coreDir.isDirectory) {
            return emptyList()
        }
        return coreDir.listFiles()
            .orEmpty()
            .filter { file ->
                if (!file.isFile) {
                    return@filter false
                }
                val name = file.name
                val lower = name.lowercase(Locale.ROOT)
                lower.endsWith(".jar")
                    && name !in CORE_JAR_SET
                    && !lower.endsWith("-sources.jar")
                    && !lower.endsWith("-javadoc.jar")
            }
            .sortedBy { it.name }
    }

    fun isEligibleGameLibrary(file: File): Boolean {
        if (!file.isFile) {
            return false
        }
        val name = file.name
        val lower = name.lowercase(Locale.ROOT)
        if (!lower.endsWith(".jar")) {
            return false
        }
        if (name in CORE_JAR_SET) {
            return false
        }
        // 排除旧版 xstream-1.4.10.jar（与 xstream 1.4.21 冲突）、旧版 json.jar（已替换为 :modules:common:sso-json）、
        // 旧版 log4j-1.2.9.jar（避免遮蔽 log4j-1.2-api）以及原版 LWJGL 2 JAR（已替换为 LWJGL 3 + LWJGLY）。
        if (lower == "xstream-1.4.10.jar" || lower == "json.jar") {
            return false
        }
        if (lower == "lwjgl.jar" || lower == "lwjgl_util.jar") {
            return false
        }
        if (lower.matches(Regex("log4j-1\\.2\\..+\\.jar"))) {
            return false
        }
        if (lower.endsWith("-sources.jar") || lower.endsWith("-javadoc.jar")) {
            return false
        }
        return true
    }

    fun hasXstreamLibrary(libraries: Collection<File>): Boolean {
        return libraries.any { it.name.lowercase(Locale.ROOT).matches(Regex("xstream(?:[-_.].+)?\\.jar")) }
    }
}

/**
 * 根项目本地游戏工作区配置与产物访问入口。
 */
abstract class GameWorkspaceExtension(private val rootProject: Project) {
    /** 自动从官方公开安装包提取原版 JAR 到缓存的任务（显式指定本地 obfGameDir 时为 null）。 */
    var fetchTask: TaskProvider<FetchVanillaGameJarsTask>? = null
        internal set

    /** 自动提取 GraphicsLib 编译依赖 JAR 的任务（显式指定 graphicsLibJar 时为 null）。 */
    var fetchGraphicsLibTask: TaskProvider<FetchGraphicsLibJarTask>? = null
        internal set

    /** 自动提取 MagicLib 编译依赖 JAR 的任务（显式指定 magicLibJar 时为 null）。 */
    var fetchMagicLibTask: TaskProvider<FetchMagicLibJarTask>? = null
        internal set

    /** 增量生成 4 个 named 核心 JAR（及可选源码 JAR）的任务。 */
    lateinit var prepareTask: TaskProvider<PrepareNamedGameJarsTask>
        internal set

    /** 离线预合并 LWJGL 3 与 LWJGLY 编译期 JAR 的任务。 */
    lateinit var prepareLwjglyTask: TaskProvider<PrepareLwjglyCompileJarTask>
        internal set

    /** 解析得到的本地游戏安装根目录（仅 runClient / saveBench 等运行期任务需要）。 */
    lateinit var gameDir: Provider<File>
        internal set

    /** 解析得到的原版核心 JAR 所在目录（默认指向自动提取的共享缓存目录）。 */
    lateinit var obfCoreDir: Provider<File>
        internal set

    /** 原版 4 个核心 JAR 文件集合（自带 fetchTask 依赖）。 */
    lateinit var obfCoreJars: FileCollection
        internal set

    /** 重映射并清洗后的 4 个 named 核心 JAR 文件集合，携带 prepareNamedGameJars 任务依赖。 */
    lateinit var namedCoreJars: FileCollection
        internal set

    /** 主目标反编译产出的 4 个 sources JAR 文件集合（未启用 deobfSources 时为空）。 */
    lateinit var namedCoreSourcesJars: FileCollection
        internal set

    /** 主目标本地 Maven 仓库根目录，承载 named 核心 JAR、POM 与 sources JAR。 */
    lateinit var namedMavenRepoDir: File
        internal set

    /** 单 JAR 反编译持久化缓存根目录。 */
    lateinit var sourcesCacheDir: File
        internal set

    /** 主目标在本地 Maven 仓库中的内容寻址版本号。 */
    lateinit var namedMavenVersion: String
        internal set

    /** 是否自动产出并挂载 named 核心 JAR 对应的 sources JAR。 */
    var deobfSourcesEnabled: Boolean = true
        internal set

    /** 当前构建工具链使用的 Vineflower 版本号。 */
    lateinit var vineflowerVersion: String
        internal set

    /** 4 个 named 核心 JAR 的本地 Maven 坐标列表，供子项目声明编译/测试依赖并自动关联源码。 */
    lateinit var namedCoreNotations: List<String>
        internal set

    /** 游戏核心目录中的原生运行库 JAR（供重映射与反编译解析字节码依赖）。 */
    lateinit var rawGameLibraryJars: FileCollection
        internal set

    /** 游戏目录中的第三方运行库 JAR（已排除 4 核心 JAR、旧版 xstream、旧版 json.jar、旧版 log4j 与原版 LWJGL 2）。 */
    lateinit var gameLibraryJars: FileCollection
        internal set

    /** 统一由 Maven 提供的 xstream 1.4.21 文件集合。 */
    lateinit var xstreamLibraryFiles: FileCollection
        internal set

    /** 离线预合并后的单一 LWJGL 3 + LWJGLY 编译期 JAR，携带 prepareLwjglyCompileJar 任务依赖。 */
    lateinit var lwjglyCompileJar: FileCollection
        internal set

    /** 当前宿主机平台对应的 LWJGL 3 原生库 JAR 集合。 */
    lateinit var lwjglNativeFiles: FileCollection
        internal set

    /** 编译期与重映射使用的 LWJGL 3 + LWJGLY 类库集合。 */
    lateinit var lwjglLibraryFiles: FileCollection
        internal set

    /** 测试运行期使用的 LWJGL 3 + LWJGLY 类库与宿主机原生库集合。 */
    lateinit var lwjglRuntimeFiles: FileCollection
        internal set

    /** GraphicsLib 编译期 JAR（默认自动提取缓存，可用 -Pssoptimizer.graphicsLibJar 覆盖）。 */
    lateinit var graphicsLibJar: FileCollection
        internal set

    /** MagicLib 编译期 JAR（默认自动提取缓存，可用 -Pssoptimizer.magicLibJar 覆盖）。 */
    lateinit var magicLibJar: FileCollection
        internal set

    internal lateinit var ensurePrimaryNamedMavenAction: () -> Unit

    /**
     * 确保主目标的本地 Maven 仓库中已就绪对应的 named JAR、POM 与（如已启用）sources JAR。
     * 在命中缓存时仅检查标记文件并直接返回。
     */
    fun ensurePrimaryNamedMavenReady() {
        ensurePrimaryNamedMavenAction()
    }

    /**
     * 按基名获取单个 named 核心 JAR 的本地 Maven 坐标（支持传入 "starfarer_obf" 或 "starfarer_obf.jar"）。
     */
    fun namedCoreNotation(baseName: String): String {
        val artifactId = GameWorkspaceLayout.coreArtifactId(baseName)
        return "${GameWorkspaceLayout.NAMED_MAVEN_GROUP}:$artifactId:$namedMavenVersion"
    }

    /**
     * 获取原版游戏核心目录中的单个 JAR 文件提供者（自带 fetchTask 任务依赖）。
     */
    fun vanillaCoreJarFile(fileName: String): Provider<RegularFile> {
        val task = fetchTask
        if (task != null) {
            return task.flatMap { it.outputDir.file(fileName) }
        }
        return obfCoreDir.map { dir ->
            rootProject.layout.projectDirectory.file(File(dir, fileName).absolutePath)
        }
    }

    /**
     * 获取原版游戏核心目录中的单个 JAR 文件集合（自带 fetchTask 任务依赖）。
     */
    fun vanillaCoreJar(fileName: String): FileCollection {
        return rootProject.files(vanillaCoreJarFile(fileName))
    }
}
