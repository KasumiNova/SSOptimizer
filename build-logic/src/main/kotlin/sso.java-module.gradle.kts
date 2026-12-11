import org.gradle.api.artifacts.VersionCatalogsExtension
import sso.GameWorkspaceExtension

plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

repositories {
    mavenCentral()
    maven { url = uri("https://maven.fabricmc.net/") }
    maven { url = uri("https://nexus.gtnewhorizons.com/repository/releases/") }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")
val workspace = rootProject.extensions.getByType<GameWorkspaceExtension>()

val gameLibraries = configurations.create("gameLibraries") {
    isCanBeConsumed = false
    isCanBeResolved = false
    isTransitive = false
}

configurations.compileOnly {
    extendsFrom(gameLibraries)
}
configurations.testCompileOnly {
    extendsFrom(gameLibraries)
}

dependencies {
    add(gameLibraries.name, workspace.gameLibraryJars)
    add(gameLibraries.name, workspace.xstreamLibraryFiles)

    compileOnly(libs.findLibrary("asm").get())
    compileOnly(libs.findLibrary("asm-commons").get())
    compileOnly(libs.findLibrary("asm-tree").get())
    compileOnly(libs.findLibrary("sponge-mixin").get())
    compileOnly(libs.findLibrary("log4j12-api").get())
    compileOnly(libs.findLibrary("log4j-api").get())
    compileOnly(libs.findLibrary("log4j-core").get())

    compileOnly(workspace.namedCoreJars)
    testCompileOnly(workspace.namedCoreJars)
}
