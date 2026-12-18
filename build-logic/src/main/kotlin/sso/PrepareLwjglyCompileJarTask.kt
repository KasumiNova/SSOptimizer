package sso

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.nio.file.Files
import javax.inject.Inject

/**
 * 离线调用 LWJGLYTransformer 将 LWJGL 3 模块与 LWJGLY 兼容类预合并为单一 JAR，
 * 供无 RfbSystemClassLoader 的编译期、重映射与 JUnit 测试使用。
 */
abstract class PrepareLwjglyCompileJarTask @Inject constructor(
    private val execOperations: ExecOperations
) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val lwjgl3Jars: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val lwjglyJars: ConfigurableFileCollection

    @get:Classpath
    abstract val transformerClasspath: ConfigurableFileCollection

    @get:Input
    abstract val mergerVersion: Property<String>

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    @TaskAction
    fun prepare() {
        val lwjgl3Files = lwjgl3Jars.files.filter { it.isFile }.sortedBy { it.name }
        val lwjglyFiles = lwjglyJars.files.filter { it.isFile }.sortedBy { it.name }
        if (lwjgl3Files.isEmpty()) {
            throw GradleException("未解析到任何 LWJGL 3 主 JAR，无法生成 LWJGLY 预合并库")
        }
        if (lwjglyFiles.isEmpty()) {
            throw GradleException("未解析到任何 LWJGLY JAR，无法生成 LWJGLY 预合并库")
        }

        val toolBytes = PrepareLwjglyCompileJarTask::class.java
            .getResourceAsStream("/sso/MergeLwjglyTool.java")
            ?.use { it.readBytes() }
            ?: throw GradleException("缺少内置预合并工具源码：/sso/MergeLwjglyTool.java")

        val destFile = outputJar.get().asFile
        destFile.parentFile?.mkdirs()

        val tempDir = Files.createTempDirectory(destFile.parentFile.toPath(), ".lwjgly-merge-")
        try {
            val toolSource = tempDir.resolve("MergeLwjglyTool.java")
            Files.write(toolSource, toolBytes)

            val arguments = mutableListOf("--output", destFile.absolutePath)
            for (jar in lwjgl3Files) {
                arguments.add("--lwjgl3")
                arguments.add(jar.absolutePath)
            }
            for (jar in lwjglyFiles) {
                arguments.add("--lwjgly")
                arguments.add(jar.absolutePath)
            }

            execOperations.javaexec {
                classpath = transformerClasspath
                mainClass.set(toolSource.toFile().absolutePath)
                args = arguments
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }
}
