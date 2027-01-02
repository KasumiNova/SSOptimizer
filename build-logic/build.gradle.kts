plugins {
    `kotlin-dsl`
}

repositories {
    gradlePluginPortal()
    mavenCentral()
    maven {
        url = uri("https://maven.fabricmc.net/")
        content {
            includeGroup("net.fabricmc")
        }
    }
}

dependencies {
    implementation(libs.tiny.remapper)
    implementation(libs.mapping.io)
    implementation(libs.asm)
    implementation(libs.asm.commons)
    implementation(libs.asm.tree)
    implementation(libs.asm.analysis)
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.gson)
    implementation(libs.vineflower)
    implementation(libs.spotless.gradle.plugin)
    implementation(libs.errorprone.gradle.plugin)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

gradlePlugin {
    plugins {
        register("ssoMapping") {
            id = "sso.mapping"
            implementationClass = "sso.MappingPlugin"
        }
        register("ssoGameWorkspace") {
            id = "sso.game-workspace"
            implementationClass = "sso.GameWorkspacePlugin"
        }
        register("ssoDevTools") {
            id = "sso.devtools"
            implementationClass = "sso.DevToolsPlugin"
        }
        register("ssoGlAudit") {
            id = "sso.gl-audit"
            implementationClass = "sso.GlCallAuditPlugin"
        }
        register("ssoCodeStyle") {
            id = "sso.code-style"
            implementationClass = "sso.CodeStylePlugin"
        }
    }
}
