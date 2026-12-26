plugins {
    id("sso.native-module")
}

ssoNative {
    moduleName.set("render")
    windowsSystemLibs.set(listOf("opengl32", "user32"))
    linuxSystemLibs.set(listOf("GL"))
}
