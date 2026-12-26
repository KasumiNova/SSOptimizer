package sso

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.compile.JavaCompile

class GlCallAuditPlugin : Plugin<Project> {
    override fun apply(rootProject: Project) {
        val allowlist = rootProject.layout.projectDirectory.file("gradle/gl-call-audit-allowlist.json")

        val auditTask = rootProject.tasks.register("auditGlCalls", AuditGlCallsTask::class.java) {
            group = "verification"
            description = "扫描生产源码集编译后字节码中的 LWJGL OpenGL/GLU 直接调用并校验白名单"
            allowlistFile.set(allowlist)
            generatedBridgeModule.set(":modules:common:flare2d-glbridge")
            failOnViolation.set(true)
            reportOutputFile.set(rootProject.layout.buildDirectory.file("reports/gl-audit/audit-summary.txt"))
        }

        val reportTask = rootProject.tasks.register("reportGlCallAudit", AuditGlCallsTask::class.java) {
            group = "verification"
            description = "输出全仓 LWJGL OpenGL/GLU 直接调用的字节码审计报告（不中断构建）"
            allowlistFile.set(allowlist)
            generatedBridgeModule.set(":modules:common:flare2d-glbridge")
            failOnViolation.set(false)
            reportOutputFile.set(rootProject.layout.buildDirectory.file("reports/gl-audit/report-summary.txt"))
        }

        val allAuditTasks = listOf(auditTask, reportTask)

        rootProject.subprojects.forEach { sub ->
            if (!shouldAuditSubproject(sub.path)) {
                return@forEach
            }
            sub.plugins.withId("java") {
                val sourceSets = sub.extensions.getByType(SourceSetContainer::class.java)
                val inputsByTask = allAuditTasks.associateWith { taskProvider ->
                    val input = rootProject.objects.newInstance(ModuleAuditInput::class.java)
                    input.modulePath.set(sub.path)
                    taskProvider.configure {
                        moduleInputs.add(input)
                    }
                    input
                }

                sourceSets.configureEach {
                    if (name in AUDITED_SOURCE_SETS) {
                        val compileTaskProvider = sub.tasks.named(compileJavaTaskName, JavaCompile::class.java)
                        val destDir = compileTaskProvider.flatMap { it.destinationDirectory }
                        for ((taskProvider, input) in inputsByTask) {
                            input.classesDirs.from(destDir)
                            taskProvider.configure {
                                dependsOn(compileTaskProvider)
                            }
                        }
                    }
                }
            }

            if (sub.path == ":modules:common:flare2d-glbridge") {
                sub.afterEvaluate {
                    val genTaskProvider = sub.tasks.named("generateGlBridge", GenerateGlBridgeTask::class.java)
                    val genDir = genTaskProvider.flatMap { it.outputJavaDir }
                    for (taskProvider in allAuditTasks) {
                        taskProvider.configure {
                            dependsOn(genTaskProvider)
                            generatedBridgeJavaDir.set(genDir)
                        }
                    }
                }
            }
        }

        rootProject.tasks.named("check") {
            dependsOn(auditTask)
        }
    }

    companion object {
        private val AUDITED_SOURCE_SETS = setOf("main", "obf")

        private fun shouldAuditSubproject(path: String): Boolean =
            path.startsWith(":modules:") || path.startsWith(":mods:")
    }
}
