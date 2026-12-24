import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.bundling.Zip
import sso.GameWorkspaceExtension

plugins {
    java
}

val modVersion = "1.0.0"
val modDirName = "SectorBench"
version = modVersion

val gameWorkspace = rootProject.extensions.getByType(GameWorkspaceExtension::class.java)

dependencies {
    compileOnly(gameWorkspace.vanillaCoreJar("starfarer.api.jar"))
    compileOnly(gameWorkspace.vanillaCoreJar("json.jar"))
    compileOnly(gameWorkspace.vanillaCoreJar("lwjgl.jar"))
    compileOnly(gameWorkspace.vanillaCoreJar("lwjgl_util.jar"))
    compileOnly(gameWorkspace.vanillaCoreJar("log4j-1.2.9.jar"))

    testImplementation(gameWorkspace.vanillaCoreJar("json.jar"))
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
