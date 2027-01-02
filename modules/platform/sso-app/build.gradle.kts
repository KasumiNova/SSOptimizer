import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import sso.GameWorkspaceExtension
import java.util.TreeSet
import java.util.zip.ZipFile

plugins {
    application
    id("sso.java-module")
}

val gameWorkspace = rootProject.extensions.getByType<GameWorkspaceExtension>()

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
    implementation(project(":modules:common:flare2d-glbridge"))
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

    for (notation in gameWorkspace.namedCoreNotations) {
        testImplementation(notation)
    }
}

tasks.test {
    useJUnitPlatform()
    // JDK 仅在启动期读取自 attach 开关，运行期设置该属性无效。
    jvmArgs("-Djdk.attach.allowAttachSelf=true")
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
    val ssoJsonArchive = project(":modules:common:sso-json").tasks.named<Jar>("jar").flatMap { it.archiveFile }
    val strideArchive = project(":modules:common:stride").tasks.named<Jar>("jar").flatMap { it.archiveFile }
    val flare2dArchive = project(":modules:common:flare2d").tasks.named<Jar>("jar").flatMap { it.archiveFile }
    val flare2dGlBridgeArchive = project(":modules:common:flare2d-glbridge").tasks.named<Jar>("jar").flatMap { it.archiveFile }
    val projectRuntimeFiles = configurations.runtimeClasspath.map { config ->
        config.incoming.artifactView {
            componentFilter { it is ProjectComponentIdentifier }
        }.files
    }
    from(sourceSets.main.get().output)
    from(
        projectRuntimeFiles.map { files ->
            val excludedJars = setOf(
                utilArchive.get().asFile,
                ssoJsonArchive.get().asFile,
                strideArchive.get().asFile,
                flare2dArchive.get().asFile,
                flare2dGlBridgeArchive.get().asFile
            )
            files.filter { it.extension == "jar" && it !in excludedJars }
                .map { zipTree(it) }
        }
    )
    dependsOn(projectRuntimeFiles, utilArchive, ssoJsonArchive, strideArchive, flare2dArchive, flare2dGlBridgeArchive)
    exclude(
        "module-info.class",
        "META-INF/versions/**",
        "META-INF/*.SF",
        "META-INF/*.DSA",
        "META-INF/*.RSA",
        "META-INF/MANIFEST.MF"
    )
    manifest.attributes(
        "SSOptimizer-Namespace" to "named",
        "Implementation-Version" to project.version.toString()
    )
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("SSOptimizer")
    archiveVersion.set("")
    archiveClassifier.set("")
    manifest.attributes("Implementation-Version" to project.version.toString())
    exclude("module-info.class", "META-INF/versions/**")
}
