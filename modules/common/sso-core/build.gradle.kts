plugins {
    id("ssoptimizer-module")
}

dependencies {
    api(project(":modules:common:sso-util"))
    api(project(":modules:api:sso-api"))
    compileOnly("com.gtnewhorizons.retrofuturabootstrap:RetroFuturaBootstrap:1.0.12") { isTransitive = false }
    implementation("org.jctools:jctools-core:4.0.5")
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}
