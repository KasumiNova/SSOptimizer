package sso

import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat

internal data class NamedMavenMaterializationSpec(
    val abi: String,
    val version: String,
    val withSources: Boolean,
    val vineflowerVersion: String,
    val mappingFile: File?,
    val coreDir: File?,
    val officialDist: OfficialGameDist?,
    val downloadMirror: String,
    val offlineMode: Boolean,
    val mavenRepoDir: File,
    val sourcesCacheDir: File
)

internal object NamedGameMavenCache {
    private val lowerHex: HexFormat = HexFormat.of()

    fun computeVersion(
        abi: String,
        mappingFile: File?,
        obfCoreFingerprint: Map<String, String>,
        sanitizerVersion: String,
        withSources: Boolean,
        vineflowerVersion: String,
        decompilerOptionsVersion: String
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun feed(part: String) {
            digest.update(part.toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
        }
        feed("abi:$abi")
        if (mappingFile != null && mappingFile.isFile) {
            feed("mapping:${WorkspaceFiles.sha256Hex(mappingFile)}")
        } else {
            feed("mapping:missing:${mappingFile?.name ?: "none"}")
        }
        for ((name, fp) in obfCoreFingerprint.entries.sortedBy { it.key }) {
            feed("core:$name=$fp")
        }
        feed("sanitizer:$sanitizerVersion")
        feed("withSources:$withSources")
        if (withSources) {
            feed("vf:$vineflowerVersion")
            feed("vfOpts:$decompilerOptionsVersion")
        }
        val shortHash = lowerHex.formatHex(digest.digest()).substring(0, 12)
        return if (withSources) "$abi-$shortHash-src" else "$abi-$shortHash"
    }

    fun fingerprintCoreDir(coreDir: File?, officialDist: OfficialGameDist?): Map<String, String> {
        if (officialDist != null) {
            return officialDist.coreJarSha256
        }
        val result = LinkedHashMap<String, String>(GameWorkspaceLayout.CORE_JAR_NAMES.size)
        for (name in GameWorkspaceLayout.CORE_JAR_NAMES) {
            val file = coreDir?.let { File(it, name) }
            result[name] = if (file != null && file.isFile) {
                WorkspaceFiles.sha256Hex(file)
            } else {
                "missing"
            }
        }
        return result
    }

    fun artifactDir(mavenRepoDir: File, artifactId: String, version: String): File {
        val groupPath = GameWorkspaceLayout.NAMED_MAVEN_GROUP.replace('.', '/')
        return File(mavenRepoDir, "$groupPath/$artifactId/$version")
    }

    fun artifactJarFile(mavenRepoDir: File, artifactId: String, version: String): File {
        return File(artifactDir(mavenRepoDir, artifactId, version), "$artifactId-$version.jar")
    }

    fun artifactSourcesJarFile(mavenRepoDir: File, artifactId: String, version: String): File {
        return File(artifactDir(mavenRepoDir, artifactId, version), "$artifactId-$version-sources.jar")
    }

    fun artifactPomFile(mavenRepoDir: File, artifactId: String, version: String): File {
        return File(artifactDir(mavenRepoDir, artifactId, version), "$artifactId-$version.pom")
    }

    fun readyMarkerFile(mavenRepoDir: File, version: String): File {
        val groupPath = GameWorkspaceLayout.NAMED_MAVEN_GROUP.replace('.', '/')
        return File(mavenRepoDir, "$groupPath/.ready/$version.ok")
    }

    fun renderPom(groupId: String, artifactId: String, version: String): String {
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0"
                     xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                     xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
              <modelVersion>4.0.0</modelVersion>
              <groupId>$groupId</groupId>
              <artifactId>$artifactId</artifactId>
              <version>$version</version>
              <packaging>jar</packaging>
            </project>
        """.trimIndent() + "\n"
    }

    fun isMaterialized(mavenRepoDir: File, version: String, withSources: Boolean): Boolean {
        val marker = readyMarkerFile(mavenRepoDir, version)
        if (!marker.isFile) {
            return false
        }
        for (jarName in GameWorkspaceLayout.CORE_JAR_NAMES) {
            val artifactId = GameWorkspaceLayout.coreArtifactId(jarName)
            val jar = artifactJarFile(mavenRepoDir, artifactId, version)
            val pom = artifactPomFile(mavenRepoDir, artifactId, version)
            if (!jar.isFile || jar.length() <= 0L || !pom.isFile || pom.length() <= 0L) {
                return false
            }
            if (withSources) {
                val sources = artifactSourcesJarFile(mavenRepoDir, artifactId, version)
                if (!sources.isFile || sources.length() <= 0L) {
                    return false
                }
            }
        }
        return true
    }

    fun ensureMaterialized(spec: NamedMavenMaterializationSpec, logger: Logger) {
        if (isMaterialized(spec.mavenRepoDir, spec.version, spec.withSources)) {
            return
        }

        val groupPath = GameWorkspaceLayout.NAMED_MAVEN_GROUP.replace('.', '/')
        val lockFile = File(File(spec.mavenRepoDir, "$groupPath/.locks"), "${spec.version}.lock").toPath()
        WorkspaceFiles.withFileLock(lockFile) {
            if (isMaterialized(spec.mavenRepoDir, spec.version, spec.withSources)) {
                return@withFileLock
            }
            materializeUnlocked(spec, logger)
        }
    }

    fun syncFromMaven(
        mavenRepoDir: File,
        version: String,
        withSources: Boolean,
        namedOutputDir: File,
        sourcesOutputDir: File?
    ) {
        namedOutputDir.mkdirs()
        for (jarName in GameWorkspaceLayout.CORE_JAR_NAMES) {
            val artifactId = GameWorkspaceLayout.coreArtifactId(jarName)
            val srcJar = artifactJarFile(mavenRepoDir, artifactId, version)
            if (!srcJar.isFile) {
                throw GradleException("本地 Maven 仓库缺少已重映射的核心 JAR：${srcJar.absolutePath}")
            }
            WorkspaceFiles.linkOrCopyAtomically(srcJar.toPath(), File(namedOutputDir, jarName).toPath())

            if (withSources && sourcesOutputDir != null) {
                val srcSources = artifactSourcesJarFile(mavenRepoDir, artifactId, version)
                if (!srcSources.isFile) {
                    throw GradleException("本地 Maven 仓库缺少反编译源码 JAR：${srcSources.absolutePath}")
                }
                val baseName = jarName.removeSuffix(".jar")
                WorkspaceFiles.linkOrCopyAtomically(
                    srcSources.toPath(),
                    File(sourcesOutputDir, "$baseName-sources.jar").toPath()
                )
            }
        }
    }

    private fun materializeUnlocked(spec: NamedMavenMaterializationSpec, logger: Logger) {
        val coreDir = spec.coreDir
            ?: throw GradleException(
                "未解析到 Starsector (${spec.abi}) 核心 JAR 目录，请通过 -Pssoptimizer.obfGameDir 或 local.properties 配置。"
            )
        val officialDist = spec.officialDist
        if (officialDist != null) {
            VanillaGameJarFetcher.ensureAvailable(
                targetAbi = spec.abi,
                installerFileName = officialDist.installerFileName,
                installerUrl = officialDist.installerUrl,
                expectedSha256 = officialDist.coreJarSha256,
                outputDir = coreDir,
                downloadMirror = spec.downloadMirror,
                offlineMode = spec.offlineMode,
                logger = logger
            )
        }

        val obfCoreJars = GameWorkspaceLayout.CORE_JAR_NAMES.map { File(coreDir, it) }
        val rawLibs = GameWorkspaceLayout.rawGameLibraryJars(coreDir)

        val groupPath = GameWorkspaceLayout.NAMED_MAVEN_GROUP.replace('.', '/')
        val stagingRoot = File(spec.mavenRepoDir, "$groupPath/.staging").apply { mkdirs() }
        val tempDir = Files.createTempDirectory(stagingRoot.toPath(), "${spec.version}-").toFile()
        try {
            val namedDir = File(tempDir, "named").apply { mkdirs() }
            NamedGameRemapper.remapCoreJars(
                mappingFile = spec.mappingFile,
                obfCoreJars = obfCoreJars,
                libraryJars = rawLibs,
                outputDir = namedDir,
                logger = logger
            )

            val namedByName = GameWorkspaceLayout.CORE_JAR_NAMES.associateWith { File(namedDir, it) }
            val sourcesByName = if (spec.withSources) {
                VineflowerDecompiler.decompileCoreJars(
                    namedCoreJarsByName = namedByName,
                    externalLibraryJars = rawLibs,
                    sourcesCacheDir = spec.sourcesCacheDir,
                    vineflowerVersion = spec.vineflowerVersion,
                    logger = logger
                )
            } else {
                emptyMap()
            }

            for (jarName in GameWorkspaceLayout.CORE_JAR_NAMES) {
                val artifactId = GameWorkspaceLayout.coreArtifactId(jarName)
                val targetDir = artifactDir(spec.mavenRepoDir, artifactId, spec.version)
                targetDir.mkdirs()

                val targetJar = artifactJarFile(spec.mavenRepoDir, artifactId, spec.version)
                WorkspaceFiles.moveAtomically(namedByName.getValue(jarName).toPath(), targetJar.toPath())

                if (spec.withSources) {
                    val cachedSources = sourcesByName.getValue(jarName)
                    val targetSources = artifactSourcesJarFile(spec.mavenRepoDir, artifactId, spec.version)
                    WorkspaceFiles.linkOrCopyAtomically(cachedSources.toPath(), targetSources.toPath())
                }

                val targetPom = artifactPomFile(spec.mavenRepoDir, artifactId, spec.version)
                val tempPom = Files.createTempFile(targetDir.toPath(), ".pom-", ".tmp")
                try {
                    Files.writeString(
                        tempPom,
                        renderPom(GameWorkspaceLayout.NAMED_MAVEN_GROUP, artifactId, spec.version),
                        StandardCharsets.UTF_8
                    )
                    WorkspaceFiles.moveAtomically(tempPom, targetPom.toPath())
                } catch (e: Throwable) {
                    Files.deleteIfExists(tempPom)
                    throw e
                }
            }

            val marker = readyMarkerFile(spec.mavenRepoDir, spec.version)
            marker.parentFile.mkdirs()
            val tempMarker = Files.createTempFile(marker.parentFile.toPath(), ".ready-", ".tmp")
            try {
                Files.writeString(tempMarker, "${spec.version}\n", StandardCharsets.UTF_8)
                WorkspaceFiles.moveAtomically(tempMarker, marker.toPath())
            } catch (e: Throwable) {
                Files.deleteIfExists(tempMarker)
                throw e
            }

            val kindLabel = if (spec.withSources) "named + sources JAR" else "named JAR"
            logger.lifecycle("✓ 已准备本地 Maven 仓库 ($kindLabel, version=${spec.version}) -> ${spec.mavenRepoDir.absolutePath}")
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
