import org.gradle.api.GradleException
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.bundling.Zip
import sso.GameWorkspaceExtension
import java.io.File

plugins {
    java
}

val modVersion = "1.0.0"
val modDirName = "SectorBench"
version = modVersion

val gameWorkspace = rootProject.extensions.getByType(GameWorkspaceExtension::class.java)

fun resolveVanillaCoreDir(): File {
    val candidates = listOfNotNull(
        gameWorkspace.obfCoreDir.orNull,
        gameWorkspace.gameDir.orNull?.let { dir ->
            val core = File(dir, "starsector-core")
            if (core.isDirectory) core else dir
        }
    )
    return candidates.firstOrNull { File(it, "starfarer.api.jar").isFile }
        ?: throw GradleException(
            "未找到原版 Starsector 目录（缺少 starfarer.api.jar），请在 local.properties 中配置 starsector.gameDir 或 ssoptimizer.obfGameDir。"
        )
}

val vanillaCoreDirProvider = providers.provider { resolveVanillaCoreDir() }
val vanillaApiJar = files(vanillaCoreDirProvider.map { File(it, "starfarer.api.jar") })
val vanillaJsonJar = files(vanillaCoreDirProvider.map { File(it, "json.jar") })
val vanillaLwjglJar = files(vanillaCoreDirProvider.map { File(it, "lwjgl.jar") })
val vanillaLwjglUtilJar = files(vanillaCoreDirProvider.map { File(it, "lwjgl_util.jar") })
val vanillaLog4jJar = files(vanillaCoreDirProvider.map { File(it, "log4j-1.2.9.jar") })

dependencies {
    compileOnly(vanillaApiJar)
    compileOnly(vanillaJsonJar)
    compileOnly(vanillaLwjglJar)
    compileOnly(vanillaLwjglUtilJar)
    compileOnly(vanillaLog4jJar)

    testImplementation(vanillaJsonJar)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(17)
}

tasks.jar {
    archiveFileName.set("SectorBench.jar")
}

tasks.test {
    useJUnitPlatform()
}

val stageBenchmarkMod = tasks.register<Sync>("stageBenchmarkMod") {
    group = "distribution"
    description = "组装可直接放入 mods/ 目录的独立 SectorBench 基准战役模组"
    dependsOn(tasks.jar)
    into(layout.buildDirectory.dir("mod/$modDirName"))

    from("mod-files") {
        filesMatching("mod_info.json") {
            expand("version" to modVersion)
        }
    }
    from(tasks.jar.flatMap { it.archiveFile }) {
        into("jars")
    }
}

val packageBenchmarkMod = tasks.register<Zip>("packageBenchmarkMod") {
    group = "distribution"
    description = "打包独立的 SectorBench 基准战役模组压缩包"
    dependsOn(stageBenchmarkMod)
    archiveBaseName.set(modDirName)
    archiveVersion.set(modVersion)
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("distributions"))
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = true

    from(layout.buildDirectory.dir("mod"))
}
