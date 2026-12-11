plugins {
    id("sso.java-module")
}

dependencies {
    implementation(project(":modules:common:sso-core"))
    implementation(project(":modules:features:sso-render"))
    implementation(libs.zstd.jni)
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}
