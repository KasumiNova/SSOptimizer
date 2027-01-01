import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalogsExtension
import sso.GameWorkspaceExtension
import sso.GameWorkspaceLayout

plugins {
    `java-library`
    idea
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

idea {
    module {
        isDownloadSources = true
    }
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")
val workspace = rootProject.extensions.getByType<GameWorkspaceExtension>()

repositories {
    exclusiveContent {
        forRepository {
            maven {
                name = "ssoNamedGameMaven"
                url = workspace.namedMavenRepoDir.toURI()
                metadataSources {
                    mavenPom()
                    artifact()
                }
            }
        }
        filter {
            includeGroup(GameWorkspaceLayout.NAMED_MAVEN_GROUP)
        }
    }
    mavenCentral()
    maven { url = uri("https://maven.fabricmc.net/") }
    maven { url = uri("https://nexus.gtnewhorizons.com/repository/releases/") }
    maven {
        url = uri("https://maven.cleanroommc.com/")
        content {
            includeGroup("com.cleanroommc")
        }
    }
}

configurations.configureEach {
    if (isCanBeResolved) {
        val currentConfig = this
        incoming.beforeResolve {
            val needsNamedGame = currentConfig.hierarchy.any { parent ->
                parent.dependencies.any { dep ->
                    dep is ExternalModuleDependency && dep.group == GameWorkspaceLayout.NAMED_MAVEN_GROUP
                }
            }
            if (needsNamedGame) {
                workspace.ensurePrimaryNamedMavenReady()
            }
        }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

val lwjgl3Version = libs.findVersion("lwjgl3").get().requiredVersion
val lwjglNativeClassifier = if (System.getProperty("os.name", "").lowercase().contains("win")) {
    "natives-windows"
} else {
    "natives-linux"
}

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
    add(gameLibraries.name, libs.findLibrary("xstream").get())
    add(gameLibraries.name, workspace.lwjglLibraryFiles)
    add(gameLibraries.name, project(":modules:common:sso-json"))

    compileOnly(libs.findLibrary("asm").get())
    compileOnly(libs.findLibrary("asm-commons").get())
    compileOnly(libs.findLibrary("asm-tree").get())
    compileOnly(libs.findLibrary("sponge-mixin").get())
    compileOnly(libs.findLibrary("log4j12-api").get())
    compileOnly(libs.findLibrary("log4j-api").get())
    compileOnly(libs.findLibrary("log4j-core").get())

    for (notation in workspace.namedCoreNotations) {
        compileOnly(notation)
        testCompileOnly(notation)
    }
    testRuntimeOnly(project(":modules:common:sso-json"))
    testRuntimeOnly(workspace.lwjglyCompileJar)
    for (artifact in listOf("lwjgl", "lwjgl-opengl", "lwjgl-openal", "lwjgl-sdl")) {
        testRuntimeOnly("org.lwjgl:$artifact:$lwjgl3Version:$lwjglNativeClassifier")
    }
}
