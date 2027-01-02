package sso

import com.diffplug.gradle.spotless.SpotlessExtension
import com.diffplug.gradle.spotless.SpotlessPlugin
import net.ltgt.gradle.errorprone.ErrorPronePlugin
import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.plugins.quality.Checkstyle
import org.gradle.api.plugins.quality.CheckstyleExtension
import org.gradle.api.plugins.quality.CheckstylePlugin
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.compile.JavaCompile

class CodeStylePlugin : Plugin<Project> {

    override fun apply(rootProject: Project) {
        require(rootProject == rootProject.rootProject) {
            "sso.code-style 只能应用在根项目"
        }

        val libs = rootProject.extensions.getByType(VersionCatalogsExtension::class.java).named("libs")
        val checkstyleVersion = libs.findVersion("checkstyle").get().requiredVersion
        val jspecifyDep = libs.findLibrary("jspecify").get()
        val errorproneCoreDep = libs.findLibrary("errorprone-core").get()
        val nullawayDep = libs.findLibrary("nullaway").get()
        val errorProneEnabled =
            rootProject.providers
                .gradleProperty("ssoptimizer.errorprone")
                .map { it.toBoolean() }
                .orElse(true)
        val fieldAlignmentMaxSpaces =
            rootProject.providers
                .gradleProperty("ssoptimizer.fieldAlignmentMaxSpaces")
                .map { it.toInt() }
                .orElse(12)
        val fieldAlignmentFail =
            rootProject.providers
                .gradleProperty("ssoptimizer.fieldAlignmentFail")
                .map { it.toBoolean() }
                .orElse(true)

        configureSpotless(rootProject)
        configureFieldAlignmentAudit(rootProject, fieldAlignmentMaxSpaces, fieldAlignmentFail)

        rootProject.subprojects {
            val subproject = this
            subproject.plugins.withId("java") {
                configureJSpecify(subproject, jspecifyDep)
                configureCheckstyle(subproject, rootProject, checkstyleVersion)
                configureErrorProne(subproject, errorproneCoreDep, nullawayDep, errorProneEnabled)
            }
        }
    }

    private fun configureSpotless(rootProject: Project) {
        rootProject.pluginManager.apply(SpotlessPlugin::class.java)
        rootProject.extensions.configure(SpotlessExtension::class.java) {
            java {
                target(
                    "modules/**/src/**/*.java",
                    "mods/**/src/**/*.java",
                    "tools/**/src/**/*.java",
                )
                targetExclude(
                    "**/build/**",
                    "**/.gradle/**",
                )
                toggleOffOn()
                removeUnusedImports()
                importOrder("", "javax|java", "\\#")
                replaceRegex(
                    "expandSingleLineJavadoc",
                    """(?m)^([ \t]*)/\*\*[ \t]+((?:[^*\r\n]|\*(?!/))+?)[ \t]+\*/[ \t]*$""",
                    "$1/**\n$1 * $2\n$1 */",
                )
                custom("joinJavaMethodOpeningParen", CodeStyleTransformers.JoinJavaMethodOpeningParenStep())
                eclipse("4.38").configFile(rootProject.file("config/codestyle/eclipse-java-formatter.xml"))
                custom("normalizeWrappedJavaMethodParams", CodeStyleTransformers.NormalizeWrappedJavaMethodParamsStep())
                trimTrailingWhitespace()
                endWithNewline()
            }

            kotlin {
                target("build-logic/src/**/*.kt")
                targetExclude("**/build/**")
                toggleOffOn()
                ktlint().setEditorConfigPath(rootProject.file(".editorconfig"))
                custom("ensureKotlinClassBodyBlankLines", CodeStyleTransformers.EnsureKotlinClassBodyBlankLinesStep())
                trimTrailingWhitespace()
                endWithNewline()
            }

            kotlinGradle {
                target(
                    "*.gradle.kts",
                    "gradle/**/*.gradle.kts",
                    "build-logic/**/*.gradle.kts",
                    "modules/**/*.gradle.kts",
                    "mods/**/*.gradle.kts",
                    "tools/**/*.gradle.kts",
                )
                targetExclude("**/build/**")
                ktlint().setEditorConfigPath(rootProject.file(".editorconfig"))
                trimTrailingWhitespace()
                endWithNewline()
            }
        }
    }

    private fun configureFieldAlignmentAudit(rootProject: Project, maxPaddingSpaces: Provider<Int>, failOnWarning: Provider<Boolean>) {
        rootProject.tasks.register("auditFieldAlignment", AuditFieldAlignmentTask::class.java) {
            group = "verification"
            description = "检测连续字段声明列对齐中的超宽填充空白并提醒按语义拆行分组"
            rootDirectory.set(rootProject.layout.projectDirectory)
            sourceFiles.from(
                rootProject.fileTree(rootProject.projectDir) {
                    include("modules/**/src/**/*.java", "mods/**/src/**/*.java", "tools/**/src/**/*.java")
                    exclude("**/build/**", "**/.gradle/**")
                }
            )
            this.maxPaddingSpaces.set(maxPaddingSpaces)
            this.failOnWarning.set(failOnWarning)
        }
    }

    private fun configureJSpecify(subproject: Project, jspecifyDep: Any) {
        subproject.dependencies.add("compileOnly", jspecifyDep)
        subproject.dependencies.add("testCompileOnly", jspecifyDep)
        subproject.plugins.withId("java-library") {
            subproject.dependencies.add("compileOnlyApi", jspecifyDep)
        }
    }

    private fun configureCheckstyle(subproject: Project, rootProject: Project, checkstyleVersion: String) {
        subproject.pluginManager.apply(CheckstylePlugin::class.java)
        subproject.extensions.configure(CheckstyleExtension::class.java) {
            toolVersion = checkstyleVersion
            configFile = rootProject.file("config/checkstyle/checkstyle.xml")
            isIgnoreFailures = false
            maxWarnings = 0
            maxErrors = 0
        }
        subproject.tasks.withType(Checkstyle::class.java).configureEach {
            exclude("**/build/generated/**")
        }
    }

    private fun configureErrorProne(subproject: Project, errorproneCoreDep: Any, nullawayDep: Any, enabled: Provider<Boolean>) {
        subproject.pluginManager.apply(ErrorPronePlugin::class.java)
        subproject.dependencies.add("errorprone", errorproneCoreDep)
        subproject.dependencies.add("errorprone", nullawayDep)

        subproject.tasks.withType(JavaCompile::class.java).configureEach {
            options.errorprone {
                this.enabled.set(enabled)
                disableWarningsInGeneratedCode.set(true)
                excludedPaths.set(".*[\\\\/]build[\\\\/]generated[\\\\/].*")
                // 本项目不引入 Guava，禁用依赖 Guava API 的替换建议；
                // StringConcatToTextBlock 在 Error Prone 2.54.0 上存在上游 NoSuchElementException 缺陷。
                disable("StringSplitter")
                disable("StringConcatToTextBlock")
                option("NullAway:JSpecifyMode", "true")
                option("NullAway:OnlyNullMarked", "true")
                option("NullAway:CheckOptionalEmptiness", "true")
                option("NullAway:HandleTestAssertionLibraries", "true")
                option("NullAway:ExcludedFieldAnnotations", "org.spongepowered.asm.mixin.Shadow")
                error("NullAway")
            }
        }
    }

}
