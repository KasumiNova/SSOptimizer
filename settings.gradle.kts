pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
        maven {
            url = uri("https://maven.fabricmc.net/")
            content {
                includeGroup("net.fabricmc")
            }
        }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "SSOptimizer"

include(":modules:common:sso-util")
include(":modules:common:sso-json")
include(":modules:common:sso-json:jmh")
project(":modules:common:sso-json:jmh").name = "sso-json-jmh"
include(":modules:common:stride")
include(":modules:common:flare2d")
include(":modules:common:flare2d-glbridge")
include(":modules:common:sso-core")
include(":modules:api:sso-api")

include(":modules:features:sso-render")
include(":modules:features:sso-campaign")
include(":modules:features:sso-combat")
include(":modules:features:sso-loading")
include(":modules:features:sso-font")
include(":modules:features:sso-ime")
include(":modules:features:sso-save")
include(":modules:features:sso-automation")
include(":modules:features:sso-debug")

include(":modules:platform:sso-app")
include(":modules:platform:sso-remap")
include(":modules:platform:sso-obf")
include(":modules:platform:sso-host-standalone")
include(":modules:platform:sso-standalone")

include(":tools:reobf")
include(":tools:mapping-subset")
include(":tools:benchmark-mod")
include(":tools:bench-job")
include(":tools:flare2d-bench")
include(":mods:sso-graphicslib")
include(":mods:sso-fwlib")
include(":mods:sso-magiclib")

// native 子模块必须显式改名，避免多个项目使用相同的 Gradle 项目名。
include(":modules:common:flare2d-glbridge:native")
project(":modules:common:flare2d-glbridge:native").name = "native-render"
include(":modules:features:sso-loading:native")
project(":modules:features:sso-loading:native").name = "native-loading"
include(":modules:features:sso-loading:native-texcompress")
project(":modules:features:sso-loading:native-texcompress").name = "native-texcompress"
include(":modules:features:sso-font:native")
project(":modules:features:sso-font:native").name = "native-font"
include(":modules:features:sso-ime:native")
project(":modules:features:sso-ime:native").name = "native-ime"
