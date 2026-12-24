import org.gradle.api.GradleException
import org.gradle.api.tasks.Copy
import sso.GameWorkspaceExtension
import java.io.File
import java.util.Properties

plugins {
    java
}

val modId = "sso-fwlib"
val modVersion = "0.1.0"
version = modVersion

val gameWorkspace = rootProject.extensions.getByType(GameWorkspaceExtension::class.java)

fun resolveCandidateGameDirs(): List<File> {
    val result = LinkedHashSet<File>()
    gameWorkspace.gameDir.orNull?.let { result.add(it) }
    gameWorkspace.obfCoreDir.orNull?.let { dir ->
        result.add(if (File(dir, "mods").isDirectory) dir else dir.parentFile)
    }
    val localPropsFile = rootProject.file("local.properties")
    if (localPropsFile.isFile) {
        val props = Properties()
        localPropsFile.inputStream().use { props.load(it) }
        for (key in props.stringPropertyNames()) {
            if (key.startsWith("starsector.gameDir") || key.startsWith("ssoptimizer.obfGameDir")) {
                val path = props.getProperty(key)?.trim()
                if (!path.isNullOrEmpty()) {
                    val f = File(path)
                    if (f.isDirectory) result.add(f)
                }
            }
        }
    }
    return result.toList()
}

fun resolveGameRootDir(): File {
    return resolveCandidateGameDirs().firstOrNull { dir ->
        File(dir, "starfarer.api.jar").isFile || File(dir, "starsector-core/starfarer.api.jar").isFile
    } ?: throw GradleException(
        "未找到 Starsector 游戏目录，请在 local.properties 中配置 starsector.gameDir 或 ssoptimizer.obfGameDir。"
    )
}

fun resolveVanillaCoreDir(): File {
    val root = resolveGameRootDir()
    val core = File(root, "starsector-core")
    return if (File(core, "starfarer.api.jar").isFile) core else root
}

val vanillaCoreDirProvider = providers.provider { resolveVanillaCoreDir() }
val vanillaJsonJar = files(vanillaCoreDirProvider.map { File(it, "json.jar") })
val vanillaLog4jJar = files(vanillaCoreDirProvider.map { File(it, "log4j-1.2.9.jar") })

repositories {
    mavenCentral()
    maven { url = uri("https://maven.fabricmc.net/") }
    maven { url = uri("https://maven.cleanroommc.com/") }
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

dependencies {
    compileOnly(project(":modules:api:sso-api"))
    compileOnly(libs.sponge.mixin)
    compileOnly(libs.mixinextras.common)
    compileOnly(libs.asm)
    compileOnly(libs.asm.tree)
    compileOnly(vanillaJsonJar)
    compileOnly(vanillaLog4jJar)

    testImplementation(project(":modules:api:sso-api"))
    testImplementation(libs.asm)
    testImplementation(libs.asm.tree)
    testImplementation(vanillaJsonJar)
    testImplementation(vanillaLog4jJar)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.processResources {
    filesMatching("sso-mod.json") {
        expand("version" to modVersion)
    }
}

tasks.jar {
    archiveBaseName.set("SSOptimizer-FWLib")
    archiveVersion.set(modVersion)
    manifest {
        attributes(
            "Implementation-Title" to "SSOptimizer-FWLib",
            "Implementation-Version" to modVersion
        )
    }
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<Copy>("stageSsoMod") {
    group = "distribution"
    description = "输出可直接放入 ssoptimizer/mods/ 目录的 SSOptimizer-FWLib 独立 JAR"
    dependsOn(tasks.jar)
    from(tasks.jar.flatMap { it.archiveFile })
    into(rootProject.layout.buildDirectory.dir("distributions/sso-mods"))
}
