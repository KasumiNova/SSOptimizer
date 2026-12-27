plugins {
    id("sso.java-module")
}

dependencies {
    api(project(":modules:common:sso-util"))
    api(project(":modules:common:stride"))
    api(project(":modules:api:sso-api"))
    compileOnly(libs.rfb) { isTransitive = false }
    implementation(libs.gson)
    implementation(libs.async.profiler)
    implementation(libs.zstd.jni)
    implementation(libs.fastutil)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.asm)
    testImplementation(libs.log4j12.api)
    testImplementation(libs.log4j.core)
}

tasks.test {
    useJUnitPlatform()
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}
