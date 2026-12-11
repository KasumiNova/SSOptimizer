plugins {
    id("ssoptimizer-module")
}

dependencies {
    implementation(project(":modules:common:sso-core"))
    implementation("it.unimi.dsi:fastutil:8.5.18")
    implementation("org.jctools:jctools-core:4.0.5")
}
