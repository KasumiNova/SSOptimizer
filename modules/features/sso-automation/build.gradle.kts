plugins {
    id("ssoptimizer-module")
}

dependencies {
    implementation(project(":modules:common:sso-core"))
    implementation("tools.profiler:async-profiler:4.5")
}
