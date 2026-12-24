import sso.GameWorkspaceExtension
import sso.GenerateGlBridgeTask

plugins {
    id("sso.java-module")
}

val gameWorkspace = rootProject.extensions.getByType<GameWorkspaceExtension>()

val generateGlBridge by tasks.registering(GenerateGlBridgeTask::class) {
    group = "build"
    description = "从游戏目录 lwjgl.jar 构建期生成 LWJGL OpenGL 桥接镜像类与类名索引"
    lwjglJar.set(gameWorkspace.obfCoreDir.map { dir ->
        val file = dir.resolve("lwjgl.jar")
        layout.projectDirectory.file(file.absolutePath)
    })
    handwrittenClasses.set(setOf(
        "GL11", "GL12", "GL13", "GL14", "GL15", "GL20", "GL30", "GL31", "GL32", "GL33",
        "GL40", "GL41", "GL42", "GL43", "GL44",
        "ARBVertexBufferObject", "EXTFramebufferObject", "ARBFramebufferObject",
        "ARBTextureStorage", "ARBBindlessTexture", "NVBindlessTexture",
        "ARBInstancedArrays", "ARBDrawInstanced", "ARBSync",
        "ARBCLEvent"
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

val gameLibraries = configurations.named("gameLibraries")
configurations.testRuntimeClasspath {
    extendsFrom(gameLibraries.get())
}

dependencies {
    implementation(project(":modules:common:sso-core"))
    implementation(project(":modules:features:sso-campaign"))
    compileOnly(libs.rfb) { isTransitive = false }
    implementation(libs.fastutil)
    implementation(libs.jctools.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)

    testImplementation(gameWorkspace.namedCoreJars)
    testImplementation(libs.asm.tree)
    testRuntimeOnly(libs.log4j12)
}

tasks.named<JavaCompile>("compileJava") {
    options.headerOutputDirectory.set(layout.projectDirectory.dir("../../../native-headers/generated"))
}

tasks.test {
    useJUnitPlatform()
}
