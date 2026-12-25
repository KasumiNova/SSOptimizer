plugins {
    java
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

dependencies {
    implementation(project(":modules:common:stride"))
    implementation(libs.jmh.core)
    annotationProcessor(libs.jmh.generator.annprocess)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.register<JavaExec>("runJmh") {
    group = "benchmark"
    description = "运行 Stride 调度器 JMH 对比基准"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.openjdk.jmh.Main")
}

tasks.register<JavaExec>("runCpuEfficiency") {
    group = "benchmark"
    description = "运行 Stride 调度器延迟分位与 CPU 膨胀比量化评测"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("github.kasuminova.stride.bench.CpuEfficiencyHarness")
}
