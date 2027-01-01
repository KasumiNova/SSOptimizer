import sso.GameWorkspaceExtension

plugins {
    id("sso.java-module")
}

val gameWorkspace = rootProject.extensions.getByType<GameWorkspaceExtension>()

dependencies {
    implementation(project(":modules:common:sso-core"))
    implementation(libs.fastutil)
    implementation(libs.jctools.core)
    compileOnly(libs.mixinextras.common) { isTransitive = false }

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.log4j12)
    testImplementation(libs.asm)
    testImplementation(libs.asm.tree)
    for (notation in gameWorkspace.namedCoreNotations) {
        testRuntimeOnly(notation)
    }
}

tasks.test {
    useJUnitPlatform()
}
