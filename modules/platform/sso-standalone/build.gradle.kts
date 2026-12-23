plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

dependencies {
    implementation(project(":modules:common:sso-util"))
    implementation(project(":modules:platform:sso-remap"))
    implementation(libs.gson)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

sourceSets.main { java.srcDir("src/dev/java") }
val obf by sourceSets.creating {
    java.srcDir("src/main/java")
    resources.srcDir("src/main/resources")
}

dependencies {
    add(obf.implementationConfigurationName, project(":modules:common:sso-util"))
    add(obf.implementationConfigurationName, libs.gson)
}

tasks.test { useJUnitPlatform() }

tasks.jar {
    archiveBaseName.set("ssoptimizer-standalone")
    manifest.attributes(
        "Main-Class" to "ssoptimizer.standalone.launch.Main",
        "SSOptimizer-Namespace" to "named",
        "Implementation-Version" to project.version.toString(),
    )
}

tasks.register<Jar>("obfJar") {
    archiveBaseName.set("ssoptimizer-standalone")
    archiveClassifier.set("obf")
    from(obf.output)
    manifest.attributes(
        "Main-Class" to "ssoptimizer.standalone.launch.Main",
        "SSOptimizer-Namespace" to "obf",
        "Implementation-Version" to project.version.toString(),
    )
}
