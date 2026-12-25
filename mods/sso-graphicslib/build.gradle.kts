import org.gradle.api.tasks.Copy
import sso.GameWorkspaceExtension

plugins {
    java
}

val modId = "sso-graphicslib"
val modVersion = "0.1.0"
version = modVersion

val gameWorkspace = rootProject.extensions.getByType(GameWorkspaceExtension::class.java)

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
    compileOnly(project(":modules:common:flare2d"))
    compileOnly(libs.sponge.mixin)
    compileOnly(libs.mixinextras.common)
    compileOnly(gameWorkspace.vanillaCoreJar("starfarer.api.jar"))
    compileOnly(gameWorkspace.vanillaCoreJar("json.jar"))
    compileOnly(gameWorkspace.vanillaCoreJar("lwjgl.jar"))
    compileOnly(gameWorkspace.vanillaCoreJar("lwjgl_util.jar"))
    compileOnly(gameWorkspace.vanillaCoreJar("log4j-1.2.9.jar"))
    compileOnly(gameWorkspace.graphicsLibJar)

    testImplementation(project(":modules:api:sso-api"))
    testImplementation(project(":modules:common:flare2d"))
    testImplementation(gameWorkspace.vanillaCoreJar("starfarer.api.jar"))
    testImplementation(gameWorkspace.vanillaCoreJar("lwjgl_util.jar"))
    testRuntimeOnly(gameWorkspace.vanillaCoreJar("log4j-1.2.9.jar"))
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
    archiveBaseName.set("SSOptimizer-GraphicsLib")
    archiveVersion.set(modVersion)
    manifest {
        attributes(
            "Implementation-Title" to "SSOptimizer-GraphicsLib",
            "Implementation-Version" to modVersion
        )
    }
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<Copy>("stageSsoMod") {
    group = "distribution"
    description = "输出可直接放入 ssoptimizer/mods/ 目录的 SSOptimizer-GraphicsLib 独立 JAR"
    dependsOn(tasks.jar)
    from(tasks.jar.flatMap { it.archiveFile })
    into(rootProject.layout.buildDirectory.dir("distributions/sso-mods"))
}
