plugins {
    java
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

repositories {
    mavenCentral()
    maven("https://nexus.gtnewhorizons.com/repository/releases/")
    maven("https://maven.fabricmc.net/")
    maven("https://maven.cleanroommc.com/")
}

dependencies {
    compileOnly(project(":modules:common:sso-util"))
    compileOnly(libs.rfb) { isTransitive = false }
    compileOnly(libs.sponge.mixin) { isTransitive = false }
    compileOnly(libs.mixinextras.common) { isTransitive = false }
    compileOnly(libs.asm.tree)
    compileOnly(libs.log4j.api)
    compileOnly(libs.xstream) { isTransitive = false }
    compileOnly(libs.lwjgly.spi) { isTransitive = false }
    compileOnly(libs.lwjgly) { isTransitive = false }
    compileOnly(libs.lwjgl3.core)
    compileOnly(libs.lwjgl3.opengl)
    compileOnly(libs.lwjgl3.openal)
    compileOnly(libs.lwjgl3.sdl)
    testImplementation(project(":modules:common:sso-util"))
    testImplementation(libs.sponge.mixin) { isTransitive = false }
    testImplementation(libs.asm.tree)
    testImplementation(libs.lwjgly.spi) { isTransitive = false }
    testImplementation(libs.lwjgly) { isTransitive = false }
    testImplementation(libs.lwjgl3.core)
    testImplementation(libs.lwjgl3.opengl)
    testImplementation(libs.lwjgl3.openal)
    testImplementation(libs.lwjgl3.sdl)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testRuntimeOnly(libs.log4j.api)
}

sourceSets.main { java.srcDir("src/dev/java") }
val obf by sourceSets.creating {
    java.srcDir("src/main/java")
    resources.srcDir("src/main/resources")
}
configurations[obf.compileOnlyConfigurationName].extendsFrom(configurations.compileOnly.get())
dependencies {
    implementation(project(":modules:platform:sso-remap"))
    add(obf.compileOnlyConfigurationName, project(":modules:platform:sso-obf"))
}

tasks.jar { manifest.attributes("SSOptimizer-Namespace" to "named") }
tasks.register<Jar>("obfJar") {
    archiveClassifier.set("obf")
    from(obf.output)
    manifest.attributes("SSOptimizer-Namespace" to "obf")
}

tasks.test { useJUnitPlatform() }

tasks.withType<JavaCompile>().configureEach {
    options.release.set(25)
    options.encoding = "UTF-8"
    options.compilerArgs.add("-proc:none")
}
