plugins {
    id("sso.java-module")
}

dependencies {
    implementation(project(":modules:api:sso-api"))
    implementation(project(":modules:common:sso-core"))
    compileOnly(libs.rfb) { isTransitive = false }

    implementation(libs.gson)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.log4j12)
}

tasks.test {
    useJUnitPlatform()
}
