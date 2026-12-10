plugins {
    id("ssoptimizer-module")
}

dependencies {
    implementation(project(":modules:api:sso-api"))
    implementation(project(":modules:internal:sso-core"))
    compileOnly("com.gtnewhorizons.retrofuturabootstrap:RetroFuturaBootstrap:1.0.12") { isTransitive = false }

    implementation("com.google.code.gson:gson:2.13.1")
}
