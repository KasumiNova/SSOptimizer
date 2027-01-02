package sso

import org.gradle.api.GradleException
import org.gradle.api.Project
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipFile

internal data class OfficialGameDist(
    val installerFileName: String,
    val installerUrl: String,
    val coreJarSha256: Map<String, String>
)

internal object OfficialModDists {

    const val GRAPHICS_LIB_MOD_ID = "shaderLib"
    const val GRAPHICS_LIB_VERSION = "1.12.4"
    const val GRAPHICS_LIB_URL = "https://bitbucket.org/DarkRevenant/graphicslib/downloads/GraphicsLib_1.12.4.7z"
    const val GRAPHICS_LIB_ARCHIVE_SHA256 = "af36c9c4a833487ee9987735f0dd857119f900fcfb8b51b45402102d43a5e326"
    const val GRAPHICS_LIB_JAR_ENTRY = "GraphicsLib/jars/Graphics.jar"
    const val GRAPHICS_LIB_JAR_SHA256 = "b67494c21ec81a26fcaad2543b7b576d8d5867f1ac78baa5fc73174679c78bc1"
    const val GRAPHICS_LIB_FOSSIC_JAR_SHA256 = "c63c8d9373767735d287b9f9ec7b36dd1feea538d0ef2a3e83b789c2ae1a7a9f"

    const val MAGIC_LIB_MOD_ID = "MagicLib"
    const val MAGIC_LIB_VERSION = "1.5.6"
    const val MAGIC_LIB_URL = "https://github.com/MagicLibStarsector/MagicLib/releases/download/1.5.6/MagicLib.zip"
    const val MAGIC_LIB_JAR_ENTRY = "MagicLib/jars/MagicLib.jar"
    const val MAGIC_LIB_JAR_SHA256 = "af028fcd67dd537024eab0082d3e78cac8508355dbd5f8731b6c243c60dae0d5"
    const val MAGIC_LIB_FOSSIC_JAR_SHA256 = "af028fcd67dd537024eab0082d3e78cac8508355dbd5f8731b6c243c60dae0d5"

}

internal data class GameTarget(
    val abi: String,
    val version: String,
    val shortId: String,
    val officialDist: OfficialGameDist? = null
)

internal object GameTargets {

    val ALL: List<GameTarget> = listOf(
        GameTarget(
            abi = "windows-0985-rc10",
            version = "0.98.5a-RC10",
            shortId = "0985",
            officialDist = OfficialGameDist(
                installerFileName = "starsector_install-0.98.5a-RC10.exe",
                installerUrl = "https://f005.backblazeb2.com/file/fractalsoftworks/release/starsector_install-0.98.5a-RC10.exe",
                coreJarSha256 = mapOf(
                    "starfarer_obf.jar" to "bc886c6a1fc7af9ac47c66d4f8b967c6eb32fd8d42d14e2ec65bfd46b2ae80ed",
                    "starfarer.api.jar" to "1e467c1961d44e1f29fd9b80f454f493419702f1679337d2daf01b86b7054e48",
                    "fs.common_obf.jar" to "713dceec380ff65628c1ec3ffe801dd15bebb58ed95143a45081c0bd4c286df4",
                    "fs.sound_obf.jar" to "ba65af487674dfdfc751d44d400b08b3e50f8944339391c32cbf234af7705b2b"
                )
            )
        ),
        GameTarget(
            abi = "windows-rc8",
            version = "0.98a-RC8",
            shortId = "098",
            officialDist = OfficialGameDist(
                installerFileName = "starsector_install-0.98a-RC8.exe",
                installerUrl = "https://f005.backblazeb2.com/file/fractalsoftworks/release/starsector_install-0.98a-RC8.exe",
                coreJarSha256 = mapOf(
                    "starfarer_obf.jar" to "5dd222b9e266d2ac2d63b3dad4983eb05caaf5a247d7dfb82aaeba47ea774cc8",
                    "starfarer.api.jar" to "a7ba18f3476ffe704729bd0a7a47443f035fea98a32ac2930eae8b391d013c2a",
                    "fs.common_obf.jar" to "5a26d047baefc6dcd763121a17d170e3b864bfb19a83d11f645ba8be49f1641b",
                    "fs.sound_obf.jar" to "d70e2760c9785770818607edd7be502ac75f7b87f8af5770c178a8d723c96dab"
                )
            )
        )
    )

    private val BY_KEY: Map<String, GameTarget> = buildMap {
        for (target in ALL) {
            put(target.abi.lowercase(Locale.ROOT), target)
            put(target.version.lowercase(Locale.ROOT), target)
            put(target.shortId.lowercase(Locale.ROOT), target)
        }
    }

    fun find(key: String): GameTarget? = BY_KEY[key.trim().lowercase(Locale.ROOT)]

    fun resolveSelected(project: Project, primaryAbi: String): List<GameTarget> {
        val raw = LocalProperties.resolve(
            project = project,
            gradleProperties = listOf("standalone.targets", "ssoptimizer.targets"),
            envVariables = listOf("SSOPTIMIZER_TARGETS"),
            localProperties = listOf("standalone.targets", "ssoptimizer.targets")
        )
        if (raw == null) {
            if (find(primaryAbi) != null) {
                return ALL
            }
            return listOf(resolveCustomTarget(project, primaryAbi))
        }
        val tokens = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            throw GradleException("standalone.targets 不能为空；可选目标：${ALL.joinToString(", ") { "${it.abi}(${it.version})" }}")
        }
        val selected = LinkedHashMap<String, GameTarget>()
        for (token in tokens) {
            val target = find(token) ?: if (token == primaryAbi) {
                resolveCustomTarget(project, primaryAbi)
            } else {
                throw GradleException(
                    "未知的打包目标：$token（支持：${ALL.joinToString(", ") { "${it.abi} / ${it.shortId} / ${it.version}" }}）"
                )
            }
            selected[target.abi] = target
        }
        return selected.values.toList()
    }

    private fun resolveCustomTarget(project: Project, abi: String): GameTarget {
        val explicitVersion = LocalProperties.resolve(
            project = project,
            gradleProperties = listOf("standalone.gameVersion", "ssoptimizer.gameVersion"),
            envVariables = listOf("SSOPTIMIZER_GAME_VERSION"),
            localProperties = listOf("standalone.gameVersion", "ssoptimizer.gameVersion")
        )
        val version = explicitVersion ?: inferVersionFromAbi(abi) ?: throw GradleException(
            "自定义游戏 ABI ($abi) 缺少对应的游戏版本号，请通过 -Pstandalone.gameVersion=<版本号> 指定（例如 0.98a-RC8 或 0.98.5a-RC10）。"
        )
        return GameTarget(abi = abi, version = version, shortId = abi.replace("-", ""))
    }

    private fun inferVersionFromAbi(abi: String): String? {
        val lower = abi.lowercase(Locale.ROOT)
        return when {
            lower.endsWith("-0985-rc10") -> "0.98.5a-RC10"
            lower.endsWith("-rc8") -> "0.98a-RC8"
            else -> null
        }
    }

    fun detectCoreJarVersion(starfarerObfJar: File): String {
        if (!starfarerObfJar.isFile) {
            throw GradleException("未找到核心游戏 JAR，无法识别版本：${starfarerObfJar.absolutePath}")
        }
        return try {
            ZipFile(starfarerObfJar).use { zip ->
                val entry = zip.getEntry("com/fs/starfarer/Version.class")
                    ?: throw GradleException("核心游戏 JAR 缺少 com/fs/starfarer/Version.class：${starfarerObfJar.absolutePath}")
                val bytes = zip.getInputStream(entry).use { it.readAllBytes() }
                parseVersionFromClassBytes(bytes, starfarerObfJar)
            }
        } catch (e: IOException) {
            throw GradleException("读取核心游戏 JAR 版本失败：${starfarerObfJar.absolutePath}（${e.message}）", e)
        }
    }

    private fun parseVersionFromClassBytes(classBytes: ByteArray, sourceJar: File): String {
        DataInputStream(ByteArrayInputStream(classBytes)).use { input ->
            if (input.readInt() != 0xCAFEBABE.toInt()) {
                throw GradleException("Version.class 魔数无效：${sourceJar.absolutePath}")
            }
            input.readUnsignedShort()
            input.readUnsignedShort()
            val cpCount = input.readUnsignedShort()
            var fallback: String? = null
            var i = 1
            while (i < cpCount) {
                val tag = input.readUnsignedByte()
                when (tag) {
                    1 -> {
                        val utf = input.readUTF()
                        if (utf.startsWith("Starsector ") && !utf.endsWith("p")) {
                            val version = utf.substring("Starsector ".length).trim()
                            if (version.isNotEmpty() && version[0].isDigit()) {
                                return version
                            }
                        }
                        if (fallback == null && utf.startsWith("0.9") && utf.contains("RC")) {
                            fallback = utf.trim()
                        }
                    }

                    3, 4, 9, 10, 11, 12, 17, 18 -> input.skipBytes(4)

                    5, 6 -> {
                        input.skipBytes(8)
                        i++
                    }

                    7, 8, 16, 19, 20 -> input.skipBytes(2)

                    15 -> input.skipBytes(3)

                    else -> throw GradleException("Version.class 包含无法识别的常量池标记 ($tag)：${sourceJar.absolutePath}")
                }
                i++
            }
            return fallback ?: throw GradleException("无法从 Version.class 提取 Starsector 版本号：${sourceJar.absolutePath}")
        }
    }

}
