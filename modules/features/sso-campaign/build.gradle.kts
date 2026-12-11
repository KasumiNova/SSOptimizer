plugins {
    id("sso.java-module")
}

dependencies {
    implementation(project(":modules:common:sso-core"))
    implementation(project(":modules:features:sso-combat"))
}
