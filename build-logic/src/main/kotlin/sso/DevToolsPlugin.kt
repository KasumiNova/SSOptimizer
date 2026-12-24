package sso

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.tasks.JavaExec
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * 提供本地开发工具任务：runClient（基于 Standalone dev 宿主）、genIdeaRuns 与 decompileDependencies。
 */
class DevToolsPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.apply(GameWorkspacePlugin::class.java)
        val workspace = project.extensions.getByType(GameWorkspaceExtension::class.java)

        registerRunClient(project, workspace)
        registerGenIdeaRuns(project)
        registerDecompileDependencies(project, workspace)
    }

    private fun registerRunClient(project: Project, workspace: GameWorkspaceExtension) {
        val hostOs = System.getProperty("os.name", "").lowercase()
        val isWindows = hostOs.contains("win")
        val platform = if (isWindows) "windows" else "linux"
        val stageTaskName = if (isWindows) "stageStandaloneWindowsDev" else "stageStandaloneLinuxDev"
        val stagedBaseDir = project.layout.buildDirectory.dir("standalone/$platform/dev")

        project.tasks.register("runClient", JavaExec::class.java) {
            group = "dev workflow"
            description = "以 Standalone dev 形态启动本地 Starsector 游戏并默认启用调试与热重载支持"
            dependsOn(stageTaskName)
            mainClass.set("com.gtnewhorizons.retrofuturabootstrap.Main")

            doFirst {
                val gameRoot = workspace.gameDir.orNull
                    ?: throw GradleException(
                        "runClient 需要完整的本地 Starsector 游戏目录。" +
                            "请通过 -Pstarsector.gameDir=<目录>、环境变量 SSOPTIMIZER_GAME_DIR 或 local.properties 配置。"
                    )
                val gameCore = GameWorkspaceLayout.detectCoreDir(gameRoot)
                if (!File(gameCore, "data/config/settings.json").isFile) {
                    throw GradleException("在 ${gameCore.absolutePath} 中未找到 data/config/settings.json，请确认 starsector.gameDir 指向有效的 Starsector 目录。")
                }

                val stagedHome = File(stagedBaseDir.get().asFile, "ssoptimizer")
                val agentJar = File(stagedHome, "agent.jar")
                val libDir = File(stagedHome, "lib")
                if (!agentJar.isFile || !libDir.isDirectory) {
                    throw GradleException("Standalone dev 暂存目录不完整：${stagedHome.absolutePath}")
                }

                val javaBin = File(
                    System.getProperty("java.home"),
                    if (isWindows) "bin/java.exe" else "bin/java"
                ).absolutePath
                val launcherCp = agentJar.absolutePath

                val noSso = project.providers.gradleProperty("ssoptimizer.runClient.noSso")
                    .map { it.equals("true", ignoreCase = true) }.getOrElse(false)

                val prepareCmd = mutableListOf(
                    javaBin, "-cp", launcherCp,
                    "ssoptimizer.standalone.launch.Main",
                    "prepare",
                    "--home", stagedHome.absolutePath,
                    "--game", gameRoot.absolutePath
                )
                if (noSso) {
                    prepareCmd.add("--no-sso")
                }
                runLauncherStep("prepare", prepareCmd)

                val configCmd = listOf(
                    javaBin, "-cp", launcherCp,
                    "ssoptimizer.standalone.launch.Main",
                    "config",
                    "--home", stagedHome.absolutePath,
                    "--game", gameRoot.absolutePath
                )
                runLauncherStep("config", configCmd)

                val workDir = File(stagedHome, "work")
                val cacheDir = File(workDir, "cache")
                val planFile = File(cacheDir, "launch.properties")
                if (!planFile.isFile) {
                    throw GradleException("Standalone prepare 未生成启动清单：${planFile.absolutePath}")
                }

                val (vmArgsFromFile, gameArgsFromFile) = parseJvmArgsFile(File(workDir, "jvm.args"), gameRoot, gameCore, workDir)
                val gameNativeDir = File(gameCore, "native/$platform")
                val optimizerNativeDir = File(stagedHome, "native/$platform")

                workingDir = gameCore
                val runtimeLibJars = resolveWhitelistedLibJars(agentJar, libDir)
                classpath = project.files(runtimeLibJars, agentJar)

                val assembledJvmArgs = mutableListOf(
                    "--enable-native-access=ALL-UNNAMED",
                    "-Dfile.encoding=UTF-8",
                    "-Dstdout.encoding=UTF-8",
                    "-Dstderr.encoding=UTF-8",
                    "-Djava.system.class.loader=com.gtnewhorizons.retrofuturabootstrap.RfbSystemClassLoader",
                    "-Dlog4j2.configurationFile=classpath:standalone-log4j2.xml",
                    "-Dmixin.env.compatLevel=JAVA_17"
                )
                for (pkg in OPEN_PACKAGES) {
                    assembledJvmArgs.add("--add-opens=$pkg=ALL-UNNAMED")
                }
                for (pkg in EXPORT_PACKAGES) {
                    assembledJvmArgs.add("--add-exports=$pkg=ALL-UNNAMED")
                }
                assembledJvmArgs.add("-Dssoptimizer.font.ttf.dir=${File(stagedHome, "fonts").absolutePath}")
                assembledJvmArgs.add("-Dssoptimizer.fontcache.dir=${File(cacheDir, "fonts").absolutePath}")
                assembledJvmArgs.add("-Dssoptimizer.bctexcache.dir=${File(cacheDir, "textures-bc").absolutePath}")
                assembledJvmArgs.add("-Dssoptimizer.scriptcache.dir=${File(cacheDir, "scripts/janino").absolutePath}")

                assembledJvmArgs.addAll(vmArgsFromFile)

                assembledJvmArgs.add("-Djdk.attach.allowAttachSelf=true")
                assembledJvmArgs.add("-XX:+EnableDynamicAgentLoading")
                assembledJvmArgs.add("-Dssoptimizer.debug.enabled=true")
                assembledJvmArgs.add("-Dssoptimizer.dev.hotswapTransform=true")

                for (dirName in listOf("saves", "screenshots", "mods", "logs")) {
                    assembledJvmArgs.add("-Dcom.fs.starfarer.settings.paths.$dirName=${File(gameRoot, dirName).absolutePath}")
                }
                assembledJvmArgs.add("-Djava.library.path=${gameNativeDir.absolutePath}${File.pathSeparator}${optimizerNativeDir.absolutePath}")
                assembledJvmArgs.add("-Dnet.java.games.input.librarypath=${gameNativeDir.absolutePath}")
                if (!isWindows) {
                    assembledJvmArgs.add("-Dcom.fs.starfarer.settings.linux=true")
                }
                for (module in listOf("render", "loading", "texcompress", "font", "ime")) {
                    val nativeLib = File(optimizerNativeDir, System.mapLibraryName("ssoptimizer_$module"))
                    assembledJvmArgs.add("-Dssoptimizer.native.path.$module=${nativeLib.absolutePath}")
                }
                val logsDir = File(gameRoot, "logs").apply { mkdirs() }
                assembledJvmArgs.add("-XX:ErrorFile=${logsDir.absolutePath.replace("%", "%%")}${File.separator}hs_err_pid%p.log")
                assembledJvmArgs.add("-XX:-CreateCoredumpOnCrash")
                assembledJvmArgs.add("-Dssoptimizer.standalone.game=${gameRoot.absolutePath}")
                assembledJvmArgs.add("-Dssoptimizer.standalone.home=${stagedHome.absolutePath}")
                assembledJvmArgs.add("-Dssoptimizer.standalone.plan=${planFile.absolutePath}")

                val extraJvmRaw = LocalProperties.resolve(
                    project = project,
                    gradleProperties = listOf("ssoptimizer.runClient.jvmArgs"),
                    envVariables = listOf("SSOPTIMIZER_RUN_CLIENT_JVM_ARGS"),
                    localProperties = listOf("ssoptimizer.runClient.jvmArgs")
                )
                if (extraJvmRaw != null) {
                    assembledJvmArgs.addAll(splitCommandArgs(extraJvmRaw))
                }
                val hasConfigFile = assembledJvmArgs.any { it.trim().startsWith("-Dssoptimizer.config.file=") }
                if (!hasConfigFile) {
                    assembledJvmArgs.add("-Dssoptimizer.config.file=${File(workDir, "ssoptimizer.json").absolutePath}")
                }
                jvmArgs(assembledJvmArgs)

                val extraGameRaw = project.providers.gradleProperty("ssoptimizer.runClient.gameArgs").orNull
                val assembledArgs = mutableListOf(
                    "--gameDir", workDir.absolutePath,
                    "--tweakClass", "ssoptimizer.standalone.host.StandaloneTweaker",
                    "--"
                )
                assembledArgs.addAll(gameArgsFromFile)
                if (!extraGameRaw.isNullOrBlank()) {
                    assembledArgs.addAll(splitCommandArgs(extraGameRaw))
                }
                args(assembledArgs)

                if (!isWindows) {
                    if (!environment.containsKey("mesa_glthread") && System.getenv("mesa_glthread") == null) {
                        environment("mesa_glthread", "false")
                    }
                    if (!environment.containsKey("__GL_THREADED_OPTIMIZATIONS") && System.getenv("__GL_THREADED_OPTIMIZATIONS") == null) {
                        environment("__GL_THREADED_OPTIMIZATIONS", "0")
                    }
                    val currentLd = System.getenv("LD_LIBRARY_PATH").orEmpty()
                    val combinedLd = listOf(optimizerNativeDir.absolutePath, gameNativeDir.absolutePath, currentLd)
                        .filter { it.isNotBlank() }
                        .joinToString(File.pathSeparator)
                    environment("LD_LIBRARY_PATH", combinedLd)
                } else {
                    val pathKey = System.getenv().keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "PATH"
                    val currentPath = System.getenv(pathKey).orEmpty()
                    val combinedPath = listOf(optimizerNativeDir.absolutePath, gameNativeDir.absolutePath, currentPath)
                        .filter { it.isNotBlank() }
                        .joinToString(File.pathSeparator)
                    environment(pathKey, combinedPath)
                }
            }
        }
    }

    private fun registerGenIdeaRuns(project: Project) {
        project.tasks.register("genIdeaRuns") {
            group = "dev workflow"
            description = "在 .run/ 目录生成 IntelliJ IDEA Gradle 运行与调试配置"
            val outputFile = project.layout.projectDirectory.file(".run/SSOptimizer RunClient.run.xml")
            outputs.file(outputFile)
            doLast {
                val target = outputFile.asFile
                target.parentFile.mkdirs()
                target.writeText(
                    """
                    <component name="ProjectRunConfigurationManager">
                      <configuration default="false" name="SSOptimizer RunClient" type="GradleRunConfiguration" factoryName="Gradle">
                        <ExternalSystemSettings>
                          <option name="executionName" />
                          <option name="externalProjectPath" value="${'$'}PROJECT_DIR${'$'}" />
                          <option name="externalSystemIdString" value="GRADLE" />
                          <option name="scriptParameters" value="" />
                          <option name="taskDescriptions">
                            <list />
                          </option>
                          <option name="taskNames">
                            <list>
                              <option value=":runClient" />
                            </list>
                          </option>
                          <option name="vmOptions" value="" />
                        </ExternalSystemSettings>
                        <ExternalSystemDebugServerProcess>false</ExternalSystemDebugServerProcess>
                        <ExternalSystemReattachDebugProcess>true</ExternalSystemReattachDebugProcess>
                        <DebugAllEnabled>false</DebugAllEnabled>
                        <RunAsTest>false</RunAsTest>
                        <method v="2" />
                      </configuration>
                    </component>
                    """.trimIndent() + "\n",
                    StandardCharsets.UTF_8
                )
                project.logger.lifecycle("✓ 已生成 IDEA 运行配置 -> ${target.absolutePath}")
            }
        }
    }

    private fun registerDecompileDependencies(project: Project, workspace: GameWorkspaceExtension) {
        val vineflowerConfig = project.configurations.create("ssoDecompiler") {
            isCanBeConsumed = false
            isCanBeResolved = true
            attributes {
                attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
                attribute(Category.CATEGORY_ATTRIBUTE, project.objects.named(Category::class.java, Category.LIBRARY))
                attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, project.objects.named(LibraryElements::class.java, LibraryElements.JAR))
                attribute(Bundling.BUNDLING_ATTRIBUTE, project.objects.named(Bundling::class.java, Bundling.EXTERNAL))
            }
        }
        val libs = project.extensions.getByType(VersionCatalogsExtension::class.java).named("libs")
        project.dependencies.add(vineflowerConfig.name, libs.findLibrary("vineflower").get())

        project.tasks.register("decompileDependencies", DecompileDependenciesTask::class.java) {
            group = "dev workflow"
            description = "使用 Vineflower 将 4 个 named 游戏 JAR 反编译至 dev-resources/sources/（带 SHA-256 缓存）"
            dependsOn(workspace.prepareTask)
            namedGameJars.from(workspace.namedCoreJars)
            decompilerClasspath.from(vineflowerConfig)
            outputDir.set(project.layout.projectDirectory.dir("dev-resources/sources"))
        }
    }

    private fun runLauncherStep(step: String, command: List<String>) {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exitCode = process.waitFor()
        if (output.isNotBlank()) {
            print(output)
        }
        if (exitCode != 0) {
            throw GradleException("Standalone $step 执行失败 (exit=$exitCode)：${command.joinToString(" ")}")
        }
    }

    private fun parseJvmArgsFile(
        jvmArgsFile: File,
        gameRoot: File,
        gameCore: File,
        workDir: File
    ): Pair<List<String>, List<String>> {
        if (!jvmArgsFile.isFile) {
            return emptyList<String>() to emptyList()
        }
        val vm = mutableListOf<String>()
        val game = mutableListOf<String>()
        var inGameSection = false
        val directivesPlaceholder = "-XX:CompilerDirectivesFile=\${compilerDirectives}"
        val lines = jvmArgsFile.readLines(StandardCharsets.UTF_8)
        for ((index, rawLine) in lines.withIndex()) {
            val line = if (index == 0 && rawLine.startsWith("\ufeff")) rawLine.substring(1) else rawLine
            if (line.isBlank() || line.trimStart().startsWith("#")) {
                continue
            }
            if (inGameSection) {
                game.add(line)
                continue
            }
            var arg = line.trimStart()
            if (arg.trimEnd() == "--") {
                inGameSection = true
                continue
            }
            if (!arg.startsWith("-D")) {
                arg = arg.trimEnd()
            }
            if (arg == directivesPlaceholder) {
                val directives = resolveCompilerDirectives(workDir)
                arg = "-XX:CompilerDirectivesFile=${preferAsciiRelativePath(gameCore, directives)}"
            } else if (arg.startsWith("-XX:CompilerDirectivesFile=")) {
                val rawPath = arg.removePrefix("-XX:CompilerDirectivesFile=")
                if (rawPath.isNotBlank()) {
                    val file = File(rawPath).let { if (it.isAbsolute) it else File(gameCore, rawPath) }
                    arg = "-XX:CompilerDirectivesFile=${preferAsciiRelativePath(gameCore, file)}"
                }
            }
            vm.add(arg)
        }
        return vm to game
    }

    private fun preferAsciiRelativePath(baseDir: File, target: File): String {
        val basePath = baseDir.toPath().toAbsolutePath().normalize()
        val targetPath = target.toPath().toAbsolutePath().normalize()
        if (basePath.root == targetPath.root) {
            val rel = basePath.relativize(targetPath).toString()
            if (rel.isNotEmpty() && rel.all { it.code < 0x80 }) {
                return rel
            }
        }
        return targetPath.toString()
    }

    private fun resolveWhitelistedLibJars(agentJar: File, libDir: File): List<File> {
        val entries = java.util.zip.ZipFile(agentJar).use { zip ->
            val entry = zip.getEntry("META-INF/ssoptimizer-runtime-libs.list") ?: return@use null
            zip.getInputStream(entry).bufferedReader(StandardCharsets.UTF_8).readLines()
                .map { it.trim() }
                .filter { it.startsWith("lib ") }
                .map { it.removePrefix("lib ").trim() }
                .filter { it.isNotEmpty() }
        }
        if (entries != null) {
            return entries.map { name ->
                val jar = File(libDir, name)
                if (!jar.isFile) {
                    throw GradleException("runClient 缺少白名单运行依赖：${jar.absolutePath}")
                }
                jar
            }
        }
        return libDir.listFiles().orEmpty().filter { it.isFile && it.extension == "jar" }.sortedBy { it.name }
    }

    private fun resolveCompilerDirectives(workDir: File): File {
        val directives = File(workDir, "compiler-directives.json")
        if (!directives.isFile) {
            directives.parentFile?.mkdirs()
            directives.writeText(
                """
                [
                  {
                    "match": [
                      "com/fs/starfarer/combat/entities/Ship.advance",
                      "com/fs/starfarer/combat/entities/Ship.render",
                      "com/fs/starfarer/combat/entities/terrain/Planet.render3d",
                      "com/fs/starfarer/campaign/ai/TacticalModule.advance",
                      "com/fs/starfarer/combat/ai/attack/AttackAIModule.evaluateAttackGroup",
                      "com/fs/starfarer/combat/ai/attack/AttackAIModule.o00000(ILcom/fs/starfarer/combat/entities/Ship;)Lcom/fs/starfarer/combat/ai/attack/A;",
                      "com/fs/starfarer/combat/ai/ThreatEvalAI.evaluateShipThreat",
                      "com/fs/starfarer/combat/ai/D.new(Lcom/fs/starfarer/combat/entities/Ship;Lcom/fs/starfarer/combat/ai/D${'$'}Oo;)V",
                      "com/fs/starfarer/combat/ai/FiringSolutionEval.computeIncomingWeaponDamage",
                      "com/fs/starfarer/combat/ai/ooOO.o00000(FFFLcom/fs/starfarer/combat/ai/ooOO${'$'}o;)V",
                      "com/fs/starfarer/combat/CollisionEngine.checkCollisions",
                      "com/fs/starfarer/combat/E/oOOO.super(Ljava/util/List;F)V",
                      "org/dark/shaders/light/LightShader.*",
                      "org/dark/shaders/util/ShaderLib.renderForeground",
                      "org/dark/graphics/plugins/ShipDestructionEffects.advance"
                    ],
                    "c2": { "Inline": ["-*.*"] }
                  }
                ]
                """.trimIndent() + "\n",
                StandardCharsets.UTF_8
            )
        }
        return directives
    }

    private fun splitCommandArgs(raw: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                quote != null -> {
                    if (c == quote) {
                        quote = null
                    } else if (c == '\\' && quote == '"' && i + 1 < raw.length) {
                        i++
                        current.append(raw[i])
                    } else {
                        current.append(c)
                    }
                }
                c == '"' || c == '\'' -> quote = c
                c.isWhitespace() -> {
                    if (current.isNotEmpty()) {
                        tokens.add(current.toString())
                        current.clear()
                    }
                }
                else -> current.append(c)
            }
            i++
        }
        if (current.isNotEmpty()) {
            tokens.add(current.toString())
        }
        return tokens
    }

    companion object {
        private val OPEN_PACKAGES = listOf(
            "java.base/java.lang",
            "java.base/java.lang.invoke",
            "java.base/java.lang.reflect",
            "java.base/java.lang.ref",
            "java.base/java.io",
            "java.base/java.nio",
            "java.base/java.text",
            "java.base/java.util",
            "java.base/java.util.concurrent",
            "java.base/java.util.concurrent.atomic",
            "java.base/java.util.concurrent.locks",
            "java.base/sun.nio.ch",
            "java.base/jdk.internal.ref",
            "java.desktop/java.awt",
            "java.desktop/java.awt.font"
        )

        private val EXPORT_PACKAGES = listOf(
            "java.base/jdk.internal.misc",
            "java.base/jdk.internal.ref",
            "java.base/sun.nio.ch"
        )
    }
}
