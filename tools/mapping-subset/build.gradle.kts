plugins {
    application
}

java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
application.mainClass.set("github.kasuminova.ssoptimizer.tool.mapping.MappingSubsetMain")

repositories {
    mavenCentral()
    maven("https://maven.fabricmc.net/")
}

dependencies {
    implementation(project(":modules:common:sso-util"))
    implementation(libs.mapping.io)
    implementation(libs.asm)
    implementation(libs.asm.tree)
    implementation(libs.gson)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.test {
    useJUnitPlatform()
}
