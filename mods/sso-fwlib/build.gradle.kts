import org.gradle.api.tasks.Copy
import sso.GameWorkspaceExtension

plugins {
    java
}

val modId = "sso-fwlib"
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
    compileOnly(libs.sponge.mixin)
    compileOnly(libs.mixinextras.common)
    compileOnly(libs.asm)
    compileOnly(libs.asm.tree)
    compileOnly(gameWorkspace.vanillaCoreJar("json.jar"))
    compileOnly(gameWorkspace.vanillaCoreJar("log4j-1.2.9.jar"))

    testImplementation(project(":modules:api:sso-api"))
    testImplementation(libs.asm)
    testImplementation(libs.asm.tree)
    testImplementation(gameWorkspace.vanillaCoreJar("json.jar"))
    testImplementation(gameWorkspace.vanillaCoreJar("log4j-1.2.9.jar"))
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
