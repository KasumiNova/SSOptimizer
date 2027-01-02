plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

dependencies {
    implementation(project(":modules:common:sso-json"))
    implementation(libs.jmh.core)
    annotationProcessor(libs.jmh.generator.annprocess)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.register<JavaExec>("runJmh") {
    group = "benchmark"
    description = "运行 sso-json 与 StringMap 的 JMH 基准测试（含 GC 分配统计）"
    dependsOn(tasks.named("classes"))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.openjdk.jmh.Main")
    val includePattern = (findProperty("jmh.include") as String?) ?: ".*"
    val warmup = (findProperty("jmh.warmup") as String?) ?: "3"
    val warmupTime = (findProperty("jmh.warmupTime") as String?) ?: "2s"
    val iterations = (findProperty("jmh.iterations") as String?) ?: "5"
    val time = (findProperty("jmh.time") as String?) ?: "2s"
    val forks = (findProperty("jmh.forks") as String?) ?: "1"
    val resultFile = layout.buildDirectory.file("reports/jmh/sso-json-result.txt")
    doFirst {
        resultFile.get().asFile.parentFile.mkdirs()
    }
    args(
        includePattern,
        "-wi", warmup,
        "-w", warmupTime,
        "-i", iterations,
        "-r", time,
        "-f", forks,
        "-prof", "gc",
        "-rf", "text",
        "-rff", resultFile.get().asFile.absolutePath,
    )
}

tasks.register<JavaExec>("runVanillaJsonJmh") {
    group = "benchmark"
    description = "使用原版 json.jar 运行同一组标准 org.json 基准以便横向对比（通过 -PssoJson.vanillaJar 指定路径）"
    dependsOn(tasks.named("classes"))
    val vanillaJarPath = findProperty("ssoJson.vanillaJar") as String?
    val resultFile = layout.buildDirectory.file("reports/jmh/vanilla-json-result.txt")
    doFirst {
        if (vanillaJarPath.isNullOrBlank() || !file(vanillaJarPath).isFile) {
            throw GradleException("请通过 -PssoJson.vanillaJar=/path/to/json.jar 指定原版 json.jar 路径。")
        }
        resultFile.get().asFile.parentFile.mkdirs()
    }
    classpath = files(
        provider { if (vanillaJarPath.isNullOrBlank()) emptyList<File>() else listOf(file(vanillaJarPath)) },
        sourceSets.main.get().output,
        configurations.runtimeClasspath.map { cfg ->
            cfg.files.filterNot { it.name.startsWith("sso-json") }
        },
    )
    mainClass.set("org.openjdk.jmh.Main")
    val defaultInclude =
        "SsoJsonBenchmark\\.(" +
            "parseShipLikeSpec|parseCommentedSpec_stripThenParse|" +
            "optReads_mixedHitAndMiss|serializeCompact|serializePrettyIndent2)"
    val includePattern = (findProperty("jmh.include") as String?) ?: defaultInclude
    val warmup = (findProperty("jmh.warmup") as String?) ?: "3"
    val warmupTime = (findProperty("jmh.warmupTime") as String?) ?: "2s"
    val iterations = (findProperty("jmh.iterations") as String?) ?: "5"
    val time = (findProperty("jmh.time") as String?) ?: "2s"
    val forks = (findProperty("jmh.forks") as String?) ?: "1"
    args(
        includePattern,
        "-wi", warmup,
        "-w", warmupTime,
        "-i", iterations,
        "-r", time,
        "-f", forks,
        "-prof", "gc",
        "-rf", "text",
        "-rff", resultFile.get().asFile.absolutePath,
    )
}
