package sso

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.TreeMap
import java.util.TreeSet

data class DirectBufferAllocationSite(
    val sourceClass: String,
    val sourceMethod: String,
    val targetOwner: String,
    val targetMember: String,
    val kind: AllocationKind
) : Comparable<DirectBufferAllocationSite> {
    override fun compareTo(other: DirectBufferAllocationSite): Int =
        compareValuesBy(
            this,
            other,
            DirectBufferAllocationSite::kind,
            DirectBufferAllocationSite::sourceClass,
            DirectBufferAllocationSite::sourceMethod,
            DirectBufferAllocationSite::targetOwner,
            DirectBufferAllocationSite::targetMember
        )
}

enum class AllocationKind {
    RAW_DIRECT_ALLOCATION,
    UNMANAGED_ARENA_CREATION
}

object DirectBufferBytecodeScanner {
    private val BUFFER_UTILS_CREATE_METHODS = setOf(
        "createByteBuffer",
        "createShortBuffer",
        "createCharBuffer",
        "createIntBuffer",
        "createLongBuffer",
        "createFloatBuffer",
        "createDoubleBuffer",
        "createPointerBuffer"
    )
    private val ARENA_FACTORY_METHODS = setOf(
        "ofShared",
        "ofConfined",
        "ofAuto",
        "global"
    )

    fun classifyInvocation(owner: String, methodName: String): AllocationKind? {
        if (owner == "java/nio/ByteBuffer" && methodName == "allocateDirect") {
            return AllocationKind.RAW_DIRECT_ALLOCATION
        }
        if (owner == "org/lwjgl/BufferUtils" && methodName in BUFFER_UTILS_CREATE_METHODS) {
            return AllocationKind.RAW_DIRECT_ALLOCATION
        }
        if (owner == "org/lwjgl/system/MemoryUtil" &&
            (methodName.startsWith("memAlloc")
                || methodName.startsWith("memAlignedAlloc")
                || methodName.startsWith("memCalloc")
                || methodName.startsWith("memRealloc"))
        ) {
            return AllocationKind.RAW_DIRECT_ALLOCATION
        }
        if (owner == "java/lang/foreign/Arena" && methodName in ARENA_FACTORY_METHODS) {
            return AllocationKind.UNMANAGED_ARENA_CREATION
        }
        return null
    }

    fun scanClassesDir(classesDir: File): Map<String, Set<DirectBufferAllocationSite>> {
        if (!classesDir.isDirectory) {
            return emptyMap()
        }
        val hits = TreeMap<String, MutableSet<DirectBufferAllocationSite>>()
        classesDir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".class") }
            .forEach { classFile ->
                val sites = scanClassBytes(classFile.readBytes())
                if (sites.isNotEmpty()) {
                    val topLevel = topLevelClassName(sites.first().sourceClass)
                    hits.computeIfAbsent(topLevel) { TreeSet() }.addAll(sites)
                }
            }
        return hits
    }

    fun scanClassBytes(bytes: ByteArray): List<DirectBufferAllocationSite> {
        val result = mutableListOf<DirectBufferAllocationSite>()
        val reader = ClassReader(bytes)
        var currentClass = ""
        reader.accept(object : ClassVisitor(Opcodes.ASM9) {
            override fun visit(
                version: Int,
                access: Int,
                name: String,
                signature: String?,
                superName: String?,
                interfaces: Array<out String>?
            ) {
                currentClass = name.replace('/', '.')
            }

            override fun visitMethod(
                access: Int,
                name: String,
                descriptor: String,
                signature: String?,
                exceptions: Array<out String>?
            ): MethodVisitor {
                return object : MethodVisitor(Opcodes.ASM9) {
                    override fun visitMethodInsn(
                        opcode: Int,
                        owner: String,
                        methodName: String,
                        desc: String,
                        isInterface: Boolean
                    ) {
                        val kind = classifyInvocation(owner, methodName)
                        if (kind != null) {
                            result.add(
                                DirectBufferAllocationSite(
                                    currentClass,
                                    name,
                                    owner.replace('/', '.'),
                                    methodName,
                                    kind
                                )
                            )
                        }
                    }

                    override fun visitInvokeDynamicInsn(
                        indName: String,
                        desc: String,
                        bsmHandle: Handle,
                        vararg bsmArgs: Any
                    ) {
                        inspectHandle(bsmHandle, name)
                        for (arg in bsmArgs) {
                            inspectArg(arg, name)
                        }
                    }

                    private fun inspectArg(arg: Any?, callerMethod: String) {
                        when (arg) {
                            is Handle -> inspectHandle(arg, callerMethod)
                            is ConstantDynamic -> {
                                inspectHandle(arg.bootstrapMethod, callerMethod)
                                for (i in 0 until arg.bootstrapMethodArgumentCount) {
                                    inspectArg(arg.getBootstrapMethodArgument(i), callerMethod)
                                }
                            }
                        }
                    }

                    private fun inspectHandle(handle: Handle, callerMethod: String) {
                        val kind = classifyInvocation(handle.owner, handle.name)
                        if (kind != null) {
                            result.add(
                                DirectBufferAllocationSite(
                                    currentClass,
                                    callerMethod,
                                    handle.owner.replace('/', '.'),
                                    handle.name,
                                    kind
                                )
                            )
                        }
                    }
                }
            }
        }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        return result
    }

    private fun topLevelClassName(className: String): String {
        val dollar = className.indexOf('$')
        return if (dollar >= 0) className.substring(0, dollar) else className
    }
}

abstract class AuditDirectBuffersTask : DefaultTask() {
    companion object {
        /**
         * 仅允许统一内存池底座（DirectBufferPool）与其运行期原生分配桥接（LwjglNativeBufferAllocator）触碰底层直接分配与 Arena。
         */
        val ALLOWED_RAW_ALLOCATORS: Set<ModuleClassKey> = setOf(
            ModuleClassKey(
                ":modules:common:sso-util",
                "github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool"
            ),
            ModuleClassKey(
                ":modules:common:flare2d",
                "github.kasuminova.flare2d.backend.LwjglNativeBufferAllocator"
            )
        )

        val ALLOWED_ARENA_OWNERS: Set<ModuleClassKey> = setOf(
            ModuleClassKey(
                ":modules:common:sso-util",
                "github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool"
            )
        )
    }

    @get:Nested
    abstract val moduleInputs: ListProperty<ModuleAuditInput>

    @get:Input
    abstract val failOnViolation: Property<Boolean>

    @get:OutputFile
    abstract val reportOutputFile: RegularFileProperty

    @TaskAction
    fun runAudit() {
        val rawViolations = TreeMap<ModuleClassKey, MutableSet<DirectBufferAllocationSite>>()
        val arenaViolations = TreeMap<ModuleClassKey, MutableSet<DirectBufferAllocationSite>>()
        val allowedWhitelistHits = TreeSet<ModuleClassKey>()

        for (input in moduleInputs.get().sortedBy { it.modulePath.get() }) {
            val modulePath = input.modulePath.get()
            for (classesDir in input.classesDirs.files) {
                val hits = DirectBufferBytecodeScanner.scanClassesDir(classesDir)
                for ((topLevelClass, sites) in hits) {
                    val key = ModuleClassKey(modulePath, topLevelClass)
                    for (site in sites) {
                        when (site.kind) {
                            AllocationKind.RAW_DIRECT_ALLOCATION -> {
                                if (key in ALLOWED_RAW_ALLOCATORS) {
                                    allowedWhitelistHits.add(key)
                                } else {
                                    rawViolations.computeIfAbsent(key) { TreeSet() }.add(site)
                                }
                            }
                            AllocationKind.UNMANAGED_ARENA_CREATION -> {
                                if (key in ALLOWED_ARENA_OWNERS) {
                                    allowedWhitelistHits.add(key)
                                } else {
                                    arenaViolations.computeIfAbsent(key) { TreeSet() }.add(site)
                                }
                            }
                        }
                    }
                }
            }
        }

        val summary = "[direct-buffer-audit] 受控底座白名单命中=${allowedWhitelistHits.size}，" +
            "违规原始直接分配类=${rawViolations.size}，未授权 Arena 创建类=${arenaViolations.size}"
        logger.lifecycle(summary)

        val reportFile = reportOutputFile.get().asFile
        reportFile.parentFile.mkdirs()
        reportFile.writeText(
            buildString {
                appendLine(summary)
                if (rawViolations.isNotEmpty()) {
                    appendLine("违规原始直接内存分配：")
                    for ((key, sites) in rawViolations) {
                        appendLine("  - $key: ${sites.joinToString("; ") { "${it.sourceMethod} -> ${it.targetOwner}.${it.targetMember}" }}")
                    }
                }
                if (arenaViolations.isNotEmpty()) {
                    appendLine("未授权 Arena 创建：")
                    for ((key, sites) in arenaViolations) {
                        appendLine("  - $key: ${sites.joinToString("; ") { "${it.sourceMethod} -> ${it.targetOwner}.${it.targetMember}" }}")
                    }
                }
            }
        )

        if (failOnViolation.get() && (rawViolations.isNotEmpty() || arenaViolations.isNotEmpty())) {
            val message = buildString {
                appendLine("直接内存分配字节码审计未通过，请改用 DirectBufferPool / ResizableDirectBuffer 或堆内 ByteBuffer.allocate：")
                if (rawViolations.isNotEmpty()) {
                    appendLine("  [禁止直接调用 ByteBuffer.allocateDirect / BufferUtils.create* / MemoryUtil.memAlloc*] 共 ${rawViolations.size} 个类：")
                    for ((key, sites) in rawViolations) {
                        val sample = sites.take(4).joinToString("; ") { "${it.sourceMethod} -> ${it.targetOwner.substringAfterLast('.')}.${it.targetMember}" }
                        appendLine("    - $key [$sample]")
                    }
                }
                if (arenaViolations.isNotEmpty()) {
                    appendLine("  [禁止绕过 DirectBufferPool 私自创建 Arena] 共 ${arenaViolations.size} 个类：")
                    for ((key, sites) in arenaViolations) {
                        val sample = sites.take(4).joinToString("; ") { "${it.sourceMethod} -> ${it.targetOwner.substringAfterLast('.')}.${it.targetMember}" }
                        appendLine("    - $key [$sample]")
                    }
                }
            }
            throw GradleException(message.trimEnd())
        }
    }
}
