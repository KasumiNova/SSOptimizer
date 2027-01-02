package sso

import org.gradle.api.Project
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Properties

internal object LocalProperties {

    private const val FILE_NAME = "local.properties"

    fun load(rootDir: File): Properties {
        val props = Properties()
        val file = File(rootDir, FILE_NAME)
        if (file.isFile) {
            FileInputStream(file).use { stream ->
                InputStreamReader(stream, StandardCharsets.UTF_8).use { reader ->
                    props.load(reader)
                }
            }
        }
        return props
    }

    fun resolve(
        project: Project,
        gradleProperties: List<String> = emptyList(),
        envVariables: List<String> = emptyList(),
        localProperties: List<String> = gradleProperties
    ): String? {
        for (name in gradleProperties) {
            val value = project.providers.gradleProperty(name).orNull?.trim()
            if (!value.isNullOrEmpty()) {
                return value
            }
        }
        for (name in envVariables) {
            val value = project.providers.environmentVariable(name).orNull?.trim()
            if (!value.isNullOrEmpty()) {
                return value
            }
        }
        val local = load(project.rootDir)
        for (name in localProperties) {
            val value = local.getProperty(name)?.trim()
            if (!value.isNullOrEmpty()) {
                return value
            }
        }
        return null
    }

    fun resolvePath(rootDir: File, rawPath: String): File {
        val trimmed = rawPath.trim()
        val expanded = if (trimmed == "~" || trimmed.startsWith("~/") || trimmed.startsWith("~\\")) {
            System.getProperty("user.home") + trimmed.substring(1)
        } else {
            trimmed
        }
        val candidate = File(expanded)
        return (if (candidate.isAbsolute) candidate else File(rootDir, expanded)).normalize()
    }

}
