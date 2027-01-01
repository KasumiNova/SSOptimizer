import sso.GameWorkspaceExtension

plugins {
    id("sso.java-module")
}

val gameWorkspace = rootProject.extensions.getByType<GameWorkspaceExtension>()

dependencies {
    implementation(project(":modules:common:sso-core"))
    implementation(project(":modules:common:flare2d-glbridge"))
    implementation(libs.fastutil)
    implementation(libs.jctools.core)
    implementation(libs.zstd.jni)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

val saveBenchSourceSet = sourceSets.create("saveBench") {
    java.srcDir("src/saveBench/java")
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += output + compileClasspath
}

val gameLibraries = configurations.named("gameLibraries")

dependencies {
    "saveBenchImplementation"(project(":modules:features:sso-automation"))
    for (notation in gameWorkspace.namedCoreNotations) {
        "saveBenchImplementation"(notation)
    }
    "saveBenchRuntimeOnly"(libs.xmlpull)
    "saveBenchRuntimeOnly"(libs.xpp3.min)
}

configurations.named("saveBenchImplementation") {
    extendsFrom(configurations.implementation.get(), configurations.compileOnly.get())
}
configurations.named("saveBenchRuntimeOnly") {
    extendsFrom(configurations.runtimeOnly.get())
}
configurations.named("saveBenchCompileClasspath") {
    extendsFrom(gameLibraries.get())
}
configurations.named("saveBenchRuntimeClasspath") {
    extendsFrom(gameLibraries.get())
}

tasks.register<JavaExec>("saveBench") {
    group = "benchmark"
    description = "Offline save serialization benchmark on a real save (no game process)"
    dependsOn(gameWorkspace.prepareTask, tasks.named(saveBenchSourceSet.classesTaskName))
    classpath = saveBenchSourceSet.runtimeClasspath
    mainClass.set("github.kasuminova.ssoptimizer.savebench.SaveBenchMain")
    jvmArgs(
        "--add-opens=java.base/java.util=ALL-UNNAMED",
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.ref=ALL-UNNAMED",
        "--add-opens=java.base/java.text=ALL-UNNAMED",
        "--add-opens=java.base/java.nio=ALL-UNNAMED",
        "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
        "--add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
        "-Xmx4g"
    )
    doFirst {
        val gameDir = providers.gradleProperty("saveBench.gameDir").orNull
            ?: gameWorkspace.gameDir.orNull?.absolutePath
            ?: throw GradleException("saveBench 需要通过 -PsaveBench.gameDir、-Pstarsector.gameDir、SSOPTIMIZER_GAME_DIR 或 local.properties 指定游戏目录")
        val saveDir = providers.gradleProperty("saveBench.saveDir").orNull
            ?: throw GradleException("saveBench 需要 -PsaveBench.saveDir=<存档目录>（绝对路径或 saves/ 下的目录名）")
        val nativePlatform = if (System.getProperty("os.name", "").lowercase().contains("win")) "windows" else "linux"
        systemProperty("sso.savebench.gameDir", gameDir)
        systemProperty("java.library.path", "$gameDir/native/$nativePlatform")
        systemProperty("sso.savebench.saveDir", saveDir)
        systemProperty("sso.savebench.mode", providers.gradleProperty("saveBench.mode").orElse("roundtrip").get())
        systemProperty("sso.savebench.profile", providers.gradleProperty("saveBench.profile").orElse("true").get())
        systemProperty(
            "sso.savebench.outputDir",
            providers.gradleProperty("saveBench.outputDir")
                .orElse(layout.buildDirectory.dir("savebench-output").get().asFile.absolutePath)
                .get()
        )
    }
}
