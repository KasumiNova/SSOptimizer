plugins {
    id("sso.java-module")
}

dependencies {
    api(project(":modules:common:sso-util"))
    api(project(":modules:api:sso-api"))
    compileOnly(libs.rfb) { isTransitive = false }
    implementation(libs.jctools.core)
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}
