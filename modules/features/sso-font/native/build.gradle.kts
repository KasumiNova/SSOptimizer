plugins {
    id("sso.native-module")
}

val hostOs = System.getProperty("os.name", "").lowercase()
val requestedTarget = providers.gradleProperty("ssoptimizer.native.target")
    .orElse(providers.gradleProperty("starsector.platform"))
    .orElse(if (hostOs.contains("win")) "windows" else "linux")
    .get()
    .lowercase()

ssoNative {
    moduleName.set("font")
    freetype.set(true)
    // Linux 交叉编译 Windows 静态 FreeType 时需要同步链接 libpng。
    if (requestedTarget == "windows" && hostOs.contains("linux")) {
        libpng.set(true)
    }
}
