import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.bundling.Zip
import org.gradle.internal.os.OperatingSystem

plugins {
    application
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

val lwjglVersion = libs.versions.lwjgl3.get()
val hostNativeClassifier = when {
    OperatingSystem.current().isWindows -> "natives-windows"
    OperatingSystem.current().isMacOsX -> "natives-macos"
    else -> "natives-linux"
}

val distNatives by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

dependencies {
    implementation(project(":modules:common:flare2d"))
    implementation(project(":modules:common:sso-util"))
    implementation(libs.lwjgl3.core)
    implementation(libs.lwjgl3.opengl)
    implementation(libs.lwjgl3.sdl)
    implementation(libs.log4j.api)
    runtimeOnly(libs.log4j.core)

    for (artifact in listOf("lwjgl", "lwjgl-opengl", "lwjgl-sdl")) {
        runtimeOnly("org.lwjgl:$artifact:$lwjglVersion:$hostNativeClassifier")
        distNatives("org.lwjgl:$artifact:$lwjglVersion:natives-linux")
        distNatives("org.lwjgl:$artifact:$lwjglVersion:natives-windows")
    }
}

application {
    mainClass.set("github.kasuminova.flare2d.bench.BenchMain")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.named<JavaExec>("run") {
    jvmArgs("-Xmx1024m", "--enable-native-access=ALL-UNNAMED")
}

val stageBenchDir = rootProject.layout.buildDirectory.dir("distributions/flare2d-bench")

val stageBench by tasks.registering(Sync::class) {
    group = "benchmark"
    description = "组装跨平台离线 Flare2D OpenGL 基准工具目录（含 Linux/Windows 原生库）"
    dependsOn(tasks.jar)
    into(stageBenchDir)

    from(tasks.jar) {
        into("lib")
    }
    from(configurations.runtimeClasspath) {
        exclude("*-natives-*")
        into("lib")
    }
    from(distNatives) {
        into("lib")
    }
    from("scripts") {
        filePermissions {
            unix("rwxr-xr-x")
        }
    }
}

val packageBench by tasks.registering(Zip::class) {
    group = "benchmark"
    description = "打包跨平台离线 Flare2D OpenGL 基准工具压缩包"
    dependsOn(stageBench)
    archiveBaseName.set("flare2d-bench")
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("distributions"))
    from(stageBenchDir) {
        exclude("*.sh")
        into("flare2d-bench")
    }
    from(stageBenchDir) {
        include("*.sh")
        into("flare2d-bench")
        filePermissions {
            unix("rwxr-xr-x")
        }
    }
}
