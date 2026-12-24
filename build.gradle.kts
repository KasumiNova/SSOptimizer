plugins {
    base
    id("sso.mapping")
    id("sso.game-workspace")
    id("sso.devtools")
}

group = "github.kasuminova.ssoptimizer"
version = "0.4.1"

allprojects {
    repositories {
        mavenCentral()
    }
}

subprojects {
    group = rootProject.group
    version = rootProject.version
}

apply(from = "gradle/standalone-distribution.gradle.kts")
apply(from = "gradle/reobf.gradle.kts")

tasks.register("doctor") {
    group = "help"
    description = "Print build environment diagnostics"
    @Suppress("UNCHECKED_CAST")
    val targets = project.extra["ssoTargets"] as List<Map<String, Any>>
    doLast {
        val mappingSource = ssoMapping.sourceDescription.get()
        val mappingExists = ssoMapping.mappingFile.get().isFile
        val gameDir = ssoGameWorkspace.gameDir.orNull?.absolutePath ?: "<未配置>"
        val obfCoreDir = ssoGameWorkspace.obfCoreDir.orNull?.absolutePath ?: "<未配置>"
        println("Project       : ${rootProject.name}")
        println("Group         : ${project.group}")
        println("Version       : ${project.version}")
        println("Game ABI      : ${ssoMapping.gameAbi.get()}")
        println("Mapping       : $mappingSource (exists=$mappingExists, subset=${ssoMapping.isSubset.get()})")
        println("Game Dir      : $gameDir")
        println("Obf Core Dir  : $obfCoreDir")
        println("Targets       : ${targets.joinToString(", ") { "${it["version"]} (${it["abi"]})" }}")
        for (target in targets) {
            @Suppress("UNCHECKED_CAST")
            val tMap = (target["mappingFile"] as org.gradle.api.provider.Provider<java.io.File>).get()
            @Suppress("UNCHECKED_CAST")
            val tSubset = (target["isSubset"] as org.gradle.api.provider.Provider<Boolean>).get()
            @Suppress("UNCHECKED_CAST")
            val tSource = (target["mappingSource"] as org.gradle.api.provider.Provider<String>).get()
            @Suppress("UNCHECKED_CAST")
            val tCoreDir = (target["obfCoreDir"] as org.gradle.api.provider.Provider<java.io.File>).orNull?.absolutePath ?: "<未配置>"
            println("  - ${target["version"]} [${target["abi"]}] : coreDir=$tCoreDir | mapping=$tSource (exists=${tMap.isFile}, subset=$tSubset)")
        }
        println("Java Runtime  : ${System.getProperty("java.runtime.version")}")
        println("Java Home     : ${System.getProperty("java.home")}")
        println("OS            : ${System.getProperty("os.name")} ${System.getProperty("os.version")}")
        val hostOs = System.getProperty("os.name", "").lowercase()
        val jdkRoot = file(System.getProperty("java.home")).let { home ->
            if (home.resolve("include").exists()) home else home.parentFile ?: home
        }
        val winCross = sso.WindowsCrossToolchain.resolve(project, hostOs.contains("win"), jdkRoot)
        for (line in winCross.diagnosticLines()) {
            println(line)
        }
    }
}

tasks.register("docsCheck") {
    group = "verification"
    description = "Validate development-environment baseline docs contract (JUnit)"
    dependsOn(":modules:platform:sso-app:docsTest")
}

tasks.register("bootstrapDev") {
    group = "dev workflow"
    description = "Initialize and verify development environment"
    dependsOn("doctor", "docsCheck")
    doLast {
        println("✓ Development environment bootstrap complete")
    }
}

tasks.register("qualityGateLocal") {
    group = "dev workflow"
    description = "Run all quality gates (docs + tests + diagnostics)"
    dependsOn("docsCheck", ":modules:platform:sso-app:test", "doctor")
    doLast {
        println("✓ All local quality gates passed")
    }
}

tasks.register("devCycle") {
    group = "dev workflow"
    description = "Daily development cycle: quality gates + build"
    dependsOn("qualityGateLocal", ":modules:platform:sso-app:classes")
    doLast {
        println("✓ Dev cycle complete")
    }
}

tasks.register("packageReleaseZips") {
    group = "distribution"
    description = "构建通过发行审计的 Windows x64 obf 压缩包"
    dependsOn("packageStandaloneWindowsObf")
}
