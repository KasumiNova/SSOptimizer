import sso.GameWorkspaceExtension

plugins {
    id("sso.java-module")
}

val gameWorkspace = rootProject.extensions.getByType<GameWorkspaceExtension>()

dependencies {
    implementation(project(":modules:common:sso-core"))
    implementation(project(":modules:features:sso-combat"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    for (notation in gameWorkspace.namedCoreNotations) {
        testRuntimeOnly(notation)
    }
}

tasks.test {
    useJUnitPlatform()
}
