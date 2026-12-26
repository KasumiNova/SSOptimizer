import sso.GameWorkspaceExtension
import sso.GenerateGlBridgeTask

plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

val gameWorkspace = rootProject.extensions.getByType<GameWorkspaceExtension>()
val lwjgl3Version = libs.versions.lwjgl3.get()
val lwjglNativeClassifier = if (System.getProperty("os.name", "").lowercase().contains("win")) {
    "natives-windows"
} else {
    "natives-linux"
}

val generateGlBridge by tasks.registering(GenerateGlBridgeTask::class) {
    group = "build"
    description = "从原版 lwjgl.jar 构建期生成 LWJGL OpenGL 桥接镜像类与类名索引"
    lwjglJar.set(gameWorkspace.vanillaCoreJarFile("lwjgl.jar"))
    handwrittenClasses.set(setOf(
        "GL11", "GL12", "GL13", "GL14", "GL15", "GL20", "GL30", "GL31", "GL32", "GL33",
        "GL40",
        "ARBVertexBufferObject", "EXTFramebufferObject", "ARBFramebufferObject",
        "ARBBindlessTexture", "NVBindlessTexture",
        "ARBSync", "ARBCLEvent"
    ))
    outputJavaDir.set(layout.buildDirectory.dir("generated/sources/glBridge/java/main"))
    outputResourceDir.set(layout.buildDirectory.dir("generated/resources/glBridge"))
}

sourceSets {
    main {
        java.srcDir(generateGlBridge.flatMap { it.outputJavaDir })
        resources.srcDir(generateGlBridge.flatMap { it.outputResourceDir })
    }
}

dependencies {
    api(project(":modules:common:flare2d"))
    implementation(project(":modules:common:sso-core"))
    implementation(project(":modules:api:sso-api"))
    implementation(project(":modules:common:sso-util"))
    compileOnly(gameWorkspace.lwjglLibraryFiles)
    compileOnly(libs.log4j12.api)
    compileOnly(libs.rfb) { isTransitive = false }
    implementation(libs.fastutil)
    implementation(libs.jctools.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(gameWorkspace.lwjglLibraryFiles)
    testRuntimeOnly(gameWorkspace.lwjglyCompileJar)
    for (artifact in listOf("lwjgl", "lwjgl-opengl", "lwjgl-openal", "lwjgl-sdl")) {
        testRuntimeOnly("org.lwjgl:$artifact:$lwjgl3Version:$lwjglNativeClassifier")
    }
    testImplementation(libs.asm.tree)
    testRuntimeOnly(libs.log4j12)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}

tasks.test {
    useJUnitPlatform()
}
