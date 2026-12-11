plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(libs.tiny.remapper)
    implementation(libs.mapping.io)
    implementation(libs.asm)
    implementation(libs.asm.commons)
    implementation(libs.asm.tree)
    implementation(libs.asm.analysis)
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
    }
}
