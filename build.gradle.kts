plugins {
    base
    id("sso.mapping")
    id("sso.game-workspace")
    id("sso.devtools")
    id("sso.gl-audit")
    id("sso.code-style")
}

group = "github.kasuminova.ssoptimizer"
version = "0.9.13"

allprojects {
    repositories {
        mavenCentral()
        maven {
            url = uri("https://maven.fabricmc.net/")
            content {
                includeGroup("net.fabricmc")
            }
        }
        maven {
            url = uri("https://nexus.gtnewhorizons.com/repository/releases/")
            content {
                includeGroup("com.gtnewhorizons.retrofuturabootstrap")
            }
        }
        maven {
            url = uri("https://maven.cleanroommc.com/")
            content {
                includeGroup("com.cleanroommc")
            }
        }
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
    val projectName = rootProject.name
    val projectGroup = project.group.toString()
    val projectVersion = project.version.toString()
    val hostOs = System.getProperty("os.name", "").lowercase()
    val jdkRoot =
        file(System.getProperty("java.home")).let { home ->
            if (home.resolve("include").exists()) home else home.parentFile ?: home
        }
    val winCrossDiagnostics = sso.WindowsCrossToolchain.resolve(project, hostOs.contains("win"), jdkRoot).diagnosticLines()

    @Suppress("UNCHECKED_CAST")
    val targets = project.extra["ssoTargets"] as List<Map<String, Any>>
    doLast {
        val mappingSource = ssoMapping.sourceDescription.get()
        val mappingExists = ssoMapping.mappingFile.get().isFile
        val gameDir = ssoGameWorkspace.gameDir.orNull?.absolutePath ?: "<未配置，仅 runClient/saveBench 需要>"
        val obfCoreDir = ssoGameWorkspace.obfCoreDir.orNull?.absolutePath ?: "<未配置>"
        println("Project       : $projectName")
        println("Group         : $projectGroup")
        println("Version       : $projectVersion")
        println("Game ABI      : ${ssoMapping.gameAbi.get()}")
        println("Mapping       : $mappingSource (exists=$mappingExists, subset=${ssoMapping.isSubset.get()})")
        println("Game Dir      : $gameDir")
        println("Obf Core Dir  : $obfCoreDir")
        println(
            "Deobf Sources : ${if (ssoGameWorkspace.deobfSourcesEnabled) "enabled" else "disabled"} (maven=${ssoGameWorkspace.namedMavenVersion}, repo=${ssoGameWorkspace.namedMavenRepoDir.absolutePath})",
        )
        println("Targets       : ${targets.joinToString(", ") { "${it["version"]} (${it["abi"]})" }}")
        for (target in targets) {
            @Suppress("UNCHECKED_CAST")
            val tMap = (target["mappingFile"] as org.gradle.api.provider.Provider<java.io.File>).get()

            @Suppress("UNCHECKED_CAST")
            val tSubset = (target["isSubset"] as org.gradle.api.provider.Provider<Boolean>).get()

            @Suppress("UNCHECKED_CAST")
            val tSource = (target["mappingSource"] as org.gradle.api.provider.Provider<String>).get()
            val tObfSource = target["obfSourceDesc"] as? String ?: "<未配置>"
            println("  - ${target["version"]} [${target["abi"]}] : core=$tObfSource | mapping=$tSource (exists=${tMap.isFile}, subset=$tSubset)")
        }
        println("Java Runtime  : ${System.getProperty("java.runtime.version")}")
        println("Java Home     : ${System.getProperty("java.home")}")
        println("OS            : ${System.getProperty("os.name")} ${System.getProperty("os.version")}")
        for (line in winCrossDiagnostics) {
            println(line)
        }
    }
}

tasks.register("bootstrapDev") {
    group = "dev workflow"
    description = "Initialize and verify development environment"
    dependsOn("doctor")
    doLast {
        println("✓ Development environment bootstrap complete")
    }
}

tasks.register("qualityGateLocal") {
    group = "dev workflow"
    description = "Run all quality gates (tests + code style + diagnostics + bytecode audits)"
    dependsOn(
        gradle.includedBuild("build-logic").task(":test"),
        "spotlessCheck",
        "auditFieldAlignment",
        "auditGlCalls",
        "auditDirectBuffers",
        "auditMixinFields",
        "doctor"
    )
    subprojects.forEach { sub ->
        sub.plugins.withId("java") {
            dependsOn(sub.tasks.named("test"))
            dependsOn(sub.tasks.named("checkstyleMain"))
            dependsOn(sub.tasks.named("checkstyleTest"))
        }
    }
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
