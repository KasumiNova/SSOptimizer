import sso.GameWorkspaceExtension

plugins {
    id("sso.java-module")
}

val gameWorkspace = rootProject.extensions.getByType<GameWorkspaceExtension>()

sourceSets {
    main {
        java.srcDir("src/generated/java")
    }
}

val gameLibraries = configurations.named("gameLibraries")
configurations.testRuntimeClasspath {
    extendsFrom(gameLibraries.get())
}

dependencies {
    implementation(project(":modules:common:sso-core"))
    implementation(project(":modules:features:sso-campaign"))
    compileOnly(libs.rfb) { isTransitive = false }
    implementation(libs.fastutil)
    implementation(libs.jctools.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)

    testImplementation(gameWorkspace.namedCoreJars)
    testImplementation(libs.asm.tree)
    testRuntimeOnly(libs.log4j12)
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}

tasks.test {
    useJUnitPlatform()
}
