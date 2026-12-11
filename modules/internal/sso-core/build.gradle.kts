plugins {
    id("ssoptimizer-module")
}

dependencies {
    api(project(":modules:common:sso-util"))
    api(project(":modules:api:sso-api"))
    compileOnly("com.gtnewhorizons.retrofuturabootstrap:RetroFuturaBootstrap:1.0.12") { isTransitive = false }
    implementation("tools.profiler:async-profiler:4.5")
    implementation("org.jctools:jctools-core:4.0.5")
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}
