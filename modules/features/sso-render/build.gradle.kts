import sso.GameWorkspaceExtension

plugins {
    id("sso.java-module")
}

val gameWorkspace = rootProject.extensions.getByType<GameWorkspaceExtension>()
val gameLibraries = configurations.named("gameLibraries")
configurations.testRuntimeClasspath {
    extendsFrom(gameLibraries.get())
}

dependencies {
    api(project(":modules:common:flare2d-glbridge"))
    implementation(project(":modules:common:sso-core"))
    implementation(project(":modules:features:sso-campaign"))
    implementation(libs.fastutil)
    implementation(libs.jctools.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)

    for (notation in gameWorkspace.namedCoreNotations) {
        testImplementation(notation)
    }
    testImplementation(libs.asm.tree)
    testRuntimeOnly(libs.log4j12)
}

tasks.test {
    useJUnitPlatform()
}
