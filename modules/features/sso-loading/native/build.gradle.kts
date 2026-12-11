plugins {
    id("sso.native-module")
}

ssoNative {
    moduleName.set("loading")
    libpng.set(true)
}
