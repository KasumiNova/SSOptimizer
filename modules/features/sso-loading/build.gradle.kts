plugins {
    id("ssoptimizer-module")
}

dependencies {
    implementation(project(":modules:common:sso-core"))
    implementation(project(":modules:features:sso-render"))
    implementation("com.github.luben:zstd-jni:1.5.7-3")
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}
