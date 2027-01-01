import sso.GameWorkspaceExtension

plugins {
    id("sso.java-module")
}

val gameWorkspace = rootProject.extensions.getByType<GameWorkspaceExtension>()

dependencies {
    implementation(project(":modules:common:sso-core"))
    implementation(project(":modules:common:flare2d-glbridge"))
    implementation(project(":modules:features:sso-render"))
    compileOnly(libs.rfb) { isTransitive = false }
    implementation(libs.zstd.jni)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testRuntimeOnly(libs.log4j12)
    testRuntimeOnly(libs.log4j.core)
    testRuntimeOnly(libs.asm)
    testRuntimeOnly(libs.rfb) { isTransitive = false }
    for (notation in gameWorkspace.namedCoreNotations) {
        testRuntimeOnly(notation)
    }
    testRuntimeOnly(gameWorkspace.gameLibraryJars)
}

tasks.test {
    useJUnitPlatform()
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}
