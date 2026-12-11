package sso

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat

/**
 * 使用 Vineflower 将 named 核心游戏 JAR 反编译到 dev-resources/sources/，带 SHA-256 增量缓存。
 */
abstract class DecompileDependenciesTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val namedGameJars: ConfigurableFileCollection

    @get:Classpath
    abstract val decompilerClasspath: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun decompile() {
        val jars = namedGameJars.files.filter { it.isFile }.sortedBy { it.name }
        if (jars.isEmpty()) {
            throw GradleException("未找到任何 named 游戏 JAR，请先确认本地游戏目录配置正确。")
        }
        val cp = decompilerClasspath.files.joinToString(File.pathSeparator) { it.absolutePath }
        if (cp.isBlank()) {
            throw GradleException("Vineflower 反编译器类路径为空。")
        }

        val outDir = outputDir.get().asFile
        outDir.mkdirs()

        val javaBin = File(
            System.getProperty("java.home"),
            if (System.getProperty("os.name").lowercase().contains("win")) "bin/java.exe" else "bin/java"
        ).absolutePath

        for (jar in jars) {
            val baseName = jar.nameWithoutExtension
            val targetSourcesJar = File(outDir, "$baseName-sources.jar")
            val hashMarker = File(outDir, ".$baseName.sha256")
            val currentHash = sha256File(jar)

            if (targetSourcesJar.isFile && hashMarker.isFile && hashMarker.readText(StandardCharsets.UTF_8).trim() == currentHash) {
                logger.lifecycle("↷ 跳过未变更的反编译目标：${jar.name}")
                continue
            }

            logger.lifecycle("▶ 正在使用 Vineflower 反编译 ${jar.name} ...")
            val tempOut = Files.createTempDirectory(outDir.toPath(), ".vineflower-").toFile()
            try {
                val command = listOf(
                    javaBin,
                    "-Xmx4g",
                    "-cp", cp,
                    "org.jetbrains.java.decompiler.main.decompiler.ConsoleDecompiler",
                    "-dgs=1",
                    "-rsy=1",
                    "-rbr=1",
                    "-lit=1",
                    "-jpr=1",
                    "-pll=120",
                    jar.absolutePath,
                    tempOut.absolutePath
                )
                val process = ProcessBuilder(command).redirectErrorStream(true).start()
                val logText = process.inputStream.bufferedReader().use { it.readText() }
                val exitCode = process.waitFor()
                if (exitCode != 0) {
                    throw GradleException("Vineflower 反编译 ${jar.name} 失败 (exit=$exitCode)：\n$logText")
                }
                val generated = File(tempOut, jar.name)
                if (!generated.isFile) {
                    throw GradleException("Vineflower 未生成预期源码归档：${generated.absolutePath}")
                }
                Files.move(generated.toPath(), targetSourcesJar.toPath(), StandardCopyOption.REPLACE_EXISTING)
                hashMarker.writeText("$currentHash\n", StandardCharsets.UTF_8)
                logger.lifecycle("✓ 反编译完成 -> ${targetSourcesJar.absolutePath}")
            } finally {
                tempOut.deleteRecursively()
            }
        }
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return HexFormat.of().formatHex(digest.digest())
    }
}
