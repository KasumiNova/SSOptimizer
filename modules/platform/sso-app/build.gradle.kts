import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import sso.GameWorkspaceExtension
import java.util.TreeSet
import java.util.zip.ZipFile

plugins {
    application
    id("sso.java-module")
}

val gameWorkspace = rootProject.extensions.getByType<GameWorkspaceExtension>()

val shade = configurations.create("shade") {
    isCanBeConsumed = false
}

val gameLibraries = configurations.named("gameLibraries")
configurations.testCompileClasspath {
    extendsFrom(gameLibraries.get())
}
configurations.testRuntimeClasspath {
    extendsFrom(gameLibraries.get())
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}

application {
    mainClass.set("github.kasuminova.ssoptimizer.App")
}

dependencies {
    implementation(project(":modules:api:sso-api"))
    implementation(project(":modules:common:sso-core"))
    implementation(project(":modules:features:sso-render"))
    implementation(project(":modules:features:sso-campaign"))
    implementation(project(":modules:features:sso-combat"))
    implementation(project(":modules:features:sso-loading"))
    implementation(project(":modules:features:sso-font"))
    implementation(project(":modules:features:sso-ime"))
    implementation(project(":modules:features:sso-save"))
    implementation(project(":modules:features:sso-automation"))
    implementation(project(":modules:features:sso-debug"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    // RFB/LaunchWrapper 传递的旧版 Gson 缺少 parseString，测试需固定此版本。
    testImplementation(libs.gson)
    testImplementation(libs.log4j12)
    testImplementation(libs.log4j.core)

    implementation(libs.fastutil)
    implementation(libs.jctools.core)
    implementation(libs.zstd.jni)
    implementation(libs.async.profiler)
    shade(libs.log4j12.api) {
        isTransitive = false
    }

    compileOnly(libs.rfb) {
        isTransitive = false
    }

    testImplementation(libs.rfb) {
        isTransitive = false
    }
    testImplementation(libs.asm)
    testImplementation(libs.asm.commons)
    testImplementation(libs.asm.tree)
    testImplementation(libs.asm.util)
    testImplementation(libs.sponge.mixin)
    // 无参 XStream 使用 XppDriver，测试运行期需补充游戏 jar 未携带的 XML Pull API 与 MXParser。
    testRuntimeOnly(libs.xmlpull)
    testRuntimeOnly(libs.xpp3.min)

    testImplementation(gameWorkspace.namedCoreJars)
}

tasks.test {
    useJUnitPlatform()
    // JDK 仅在启动期读取自 attach 开关，运行期设置该属性无效。
    jvmArgs("-Djdk.attach.allowAttachSelf=true")
    // nativeIT 的 native 库与模块加载缓存会驻留测试 JVM，必须与普通测试隔离。
    exclude("**/*IT.class")
    systemProperty("project.rootDir", rootProject.rootDir.absolutePath)
    // JDK 25 的 XStream 集成测试需要与游戏运行时相同的模块开放。
    jvmArgs(
        "--add-opens=java.base/java.util=ALL-UNNAMED",
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.ref=ALL-UNNAMED",
        "--add-opens=java.base/java.text=ALL-UNNAMED",
        "--add-opens=java.base/java.nio=ALL-UNNAMED",
        "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
        "--add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED"
    )
}

tasks.register<Test>("nativeIT") {
    group = "verification"
    description = "Run native-library integration tests (*IT) in a dedicated JVM"
    dependsOn(
        ":modules:features:sso-render:native-render:assembleRelease",
        ":modules:features:sso-loading:native-loading:assembleRelease",
        ":modules:features:sso-loading:native-texcompress:assembleRelease",
        ":modules:features:sso-font:native-font:assembleRelease",
        ":modules:features:sso-ime:native-ime:assembleRelease"
    )
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    include("**/*IT.class")
    systemProperty("project.rootDir", rootProject.rootDir.absolutePath)
    jvmArgs(
        "--add-opens=java.base/java.util=ALL-UNNAMED",
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.ref=ALL-UNNAMED",
        "--add-opens=java.base/java.text=ALL-UNNAMED",
        "--add-opens=java.base/java.nio=ALL-UNNAMED",
        "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
        "--add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED"
    )
}

tasks.named("check") {
    dependsOn("nativeIT")
}

val docsTestSourceSet = sourceSets.create("docsTest") {
    java.srcDir("src/docsTest/java")
}

val jmhSourceSet = sourceSets.create("jmh") {
    java.srcDir("src/jmh/java")
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += output + compileClasspath
}

configurations[jmhSourceSet.implementationConfigurationName].extendsFrom(
    configurations.implementation.get()
)
configurations[jmhSourceSet.runtimeOnlyConfigurationName].extendsFrom(
    configurations.runtimeOnly.get()
)

dependencies {
    "docsTestImplementation"(platform(libs.junit.bom))
    "docsTestImplementation"(libs.junit.jupiter)
    "docsTestRuntimeOnly"(libs.junit.platform.launcher)

    "jmhImplementation"(libs.jmh.core)
    "jmhImplementation"(libs.txw2)
    "jmhAnnotationProcessor"(libs.jmh.generator.annprocess)
    "jmhRuntimeOnly"(libs.log4j12)
}

tasks.register<Test>("docsTest") {
    group = "verification"
    description = "Run documentation contract tests"
    testClassesDirs = docsTestSourceSet.output.classesDirs
    classpath = docsTestSourceSet.runtimeClasspath
    useJUnitPlatform()
    systemProperty("project.rootDir", rootProject.rootDir.absolutePath)
}

tasks.register<JavaExec>("jmh") {
    group = "benchmark"
    description = "Run JMH benchmarks"
    dependsOn(":modules:features:sso-render:native-render:assemble")
    dependsOn(":modules:features:sso-loading:native-loading:assemble")
    dependsOn(tasks.named(jmhSourceSet.classesTaskName))
    classpath = jmhSourceSet.runtimeClasspath
    mainClass.set("org.openjdk.jmh.Main")
    val includePattern = providers.gradleProperty("jmhInclude").orElse(".*CollisionGridCollectorBenchmark.*")
    val warmupIterations = providers.gradleProperty("jmhWarmupIterations").orElse("3")
    val measurementIterations = providers.gradleProperty("jmhIterations").orElse("5")
    val warmupTime = providers.gradleProperty("jmhWarmupTime").orElse("300ms")
    val measurementTime = providers.gradleProperty("jmhTime").orElse("300ms")
    val forks = providers.gradleProperty("jmhForks").orElse("1")
    val timeUnit = providers.gradleProperty("jmhTimeUnit").orElse("us")
    val jmhCorpus = providers.gradleProperty("jmhCorpus").orNull
    val jmhQueueCapacity = providers.gradleProperty("jmhQueueCapacity").orNull
    val jmhBatchSize = providers.gradleProperty("jmhBatchSize").orNull
    val jmhSaveCorpusDir = providers.gradleProperty("jmhSaveCorpusDir").orNull
    val nativeLibraryPath = providers.gradleProperty("jmhNativePath").orElse(
        rootProject.layout.projectDirectory.file("modules/features/sso-render/native/build/lib/main/debug/${System.mapLibraryName("ssoptimizer_render")}").asFile.absolutePath
    )
    val nativeLoadingLibraryPath = providers.gradleProperty("jmhNativeLoadingPath").orElse(
        rootProject.layout.projectDirectory.file("modules/features/sso-loading/native/build/lib/main/debug/${System.mapLibraryName("ssoptimizer_loading")}").asFile.absolutePath
    )
    val extraArgs = mutableListOf<String>()
    if (jmhCorpus != null) {
        extraArgs += listOf("-p", "corpus=$jmhCorpus")
    }
    if (jmhQueueCapacity != null) {
        extraArgs += listOf("-p", "queueCapacity=$jmhQueueCapacity")
    }
    if (jmhBatchSize != null) {
        extraArgs += listOf("-p", "batchSize=$jmhBatchSize")
    }
    args(
        includePattern.get(),
        "-wi", warmupIterations.get(),
        "-i", measurementIterations.get(),
        "-f", forks.get(),
        "-w", warmupTime.get(),
        "-r", measurementTime.get(),
        "-bm", "avgt",
        "-tu", timeUnit.get(),
        "-jvmArgsAppend", "-Dssoptimizer.native.path=${nativeLibraryPath.get()} -Dssoptimizer.native.path.loading=${nativeLoadingLibraryPath.get()}",
        *if (jmhSaveCorpusDir != null) arrayOf("-jvmArgsAppend", "-Dssoptimizer.saveCorpusDir=$jmhSaveCorpusDir") else emptyArray(),
        *extraArgs.toTypedArray()
    )
}

val generatedMixinListDir = layout.buildDirectory.dir("generated/mixin-list")

val generateMixinConfigList by tasks.registering {
    group = "build"
    description = "扫描子项目产物中的 mixins.ssoptimizer.*.json 并生成 META-INF/ssoptimizer-mixins.list"
    val projectRuntimeFiles = configurations.runtimeClasspath.map { config ->
        config.incoming.artifactView {
            componentFilter { it is ProjectComponentIdentifier }
        }.files
    }
    inputs.files(projectRuntimeFiles)
    outputs.dir(generatedMixinListDir)
    doLast {
        val pattern = Regex("^mixins\\.ssoptimizer\\.[^/]+\\.json$")
        val configs = TreeSet<String>()
        for (file in projectRuntimeFiles.get().files) {
            if (!file.exists()) continue
            if (file.isDirectory) {
                file.listFiles()
                    ?.filter { it.isFile && pattern.matches(it.name) }
                    ?.forEach { configs.add(it.name) }
            } else if (file.extension == "jar") {
                ZipFile(file).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val name = entries.nextElement().name
                        if (pattern.matches(name)) {
                            configs.add(name)
                        }
                    }
                }
            }
        }
        if (configs.isEmpty()) {
            throw GradleException("未在子项目运行期类路径中找到任何 mixins.ssoptimizer.*.json 配置")
        }
        val outputFile = generatedMixinListDir.get().file("META-INF/ssoptimizer-mixins.list").asFile
        outputFile.parentFile.mkdirs()
        outputFile.writeText(configs.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
    }
}

tasks.processResources {
    from(generateMixinConfigList)
}

tasks.register<Jar>("standalonePayload") {
    destinationDirectory.set(layout.buildDirectory.dir("standalone"))
    archiveFileName.set("SSOptimizer-payload.jar")
    val utilArchive = project(":modules:common:sso-util").tasks.named<Jar>("jar").flatMap { it.archiveFile }
    from(sourceSets.main.get().output)
    from({
        val excludedUtil = utilArchive.get().asFile
        configurations.runtimeClasspath.get()
            .filter { it.extension == "jar" && it != excludedUtil }
            .map { zipTree(it) }
    })
    dependsOn(configurations.runtimeClasspath)
    exclude(
        "module-info.class", "META-INF/versions/**",
        "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/MANIFEST.MF"
    )
    manifest.attributes("SSOptimizer-Namespace" to "named")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("SSOptimizer")
    archiveVersion.set("")
    archiveClassifier.set("")

    dependsOn(configurations.runtimeClasspath, shade)
    from({
        (configurations.runtimeClasspath.get().files + shade.resolve())
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    })

    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    // RFB 会将含 module-info 的 jar 按命名模块加载，且不解析 multi-release 变体，必须剔除这两类条目。
    exclude("module-info.class", "META-INF/versions/**")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
