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
    testImplementation(libs.asm.tree)
    testImplementation(libs.log4j12.api)
    testImplementation(libs.log4j.core)
}

tasks.test {
    useJUnitPlatform()
}

val generatedVersionDir = layout.buildDirectory.dir("generated/sso-version")
val projectVersionText = project.version.toString()

val generateVersionResource by tasks.registering {
    inputs.property("ssoVersion", projectVersionText)
    outputs.dir(generatedVersionDir)
    doLast {
        val outputFile = generatedVersionDir.get().file("META-INF/ssoptimizer-version.txt").asFile
        outputFile.parentFile.mkdirs()
        outputFile.writeText(projectVersionText + "\n", Charsets.UTF_8)
    }
}

tasks.named<Copy>("processResources") {
    from(generateVersionResource)
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}
