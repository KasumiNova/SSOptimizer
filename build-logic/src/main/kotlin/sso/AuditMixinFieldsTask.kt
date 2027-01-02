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
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.TreeMap
import java.util.TreeSet

enum class MixinFieldViolationKind {
    EXTERNAL_TYPE_OR_ARRAY,
    STATIC_MUTABLE_FIELD,
    STATE_CLASS_IMPLEMENTS_EXTERNAL_INTERFACE
}

data class MixinInjectedFieldViolation(
    val mixinClass: String,
    val fieldName: String,
    val descriptor: String,
    val isStatic: Boolean,
    val kind: MixinFieldViolationKind,
    val detail: String = ""
) : Comparable<MixinInjectedFieldViolation> {
    override fun compareTo(other: MixinInjectedFieldViolation): Int =
        compareValuesBy(
            this,
            other,
            MixinInjectedFieldViolation::kind,
            MixinInjectedFieldViolation::mixinClass,
            MixinInjectedFieldViolation::fieldName,
            MixinInjectedFieldViolation::descriptor
        )
}

data class MixinFieldScanResult(
    val scannedMixinCount: Int,
    val violations: Map<String, Set<MixinInjectedFieldViolation>>,
    val primitiveFieldMixins: Map<String, Set<String>>
)

object MixinFieldBytecodeScanner {
    private const val MIXIN_ANNOTATION = "Lorg/spongepowered/asm/mixin/Mixin;"
    private const val SHADOW_ANNOTATION = "Lorg/spongepowered/asm/mixin/Shadow;"

    private val PRIMITIVE_DESCRIPTORS = setOf("Z", "B", "C", "S", "I", "J", "F", "D")

    private val SSO_PRIVATE_OWNER_PREFIXES = listOf(
        "github/kasuminova/",
        "ssoptimizer/"
    )

    private val FORBIDDEN_STATE_INTERFACES = setOf(
        "java/lang/Runnable",
        "java/util/Collection",
        "java/util/List",
        "java/util/Map",
        "java/util/Set",
        "java/util/Queue",
        "java/util/Deque",
        "java/lang/Iterable",
        "java/lang/CharSequence"
    )

    fun isSsoPrivateObjectDescriptor(descriptor: String): Boolean {
        if (!descriptor.startsWith("L") || !descriptor.endsWith(";")) {
            return false
        }
        val internalName = descriptor.substring(1, descriptor.length - 1)
        return SSO_PRIVATE_OWNER_PREFIXES.any { internalName.startsWith(it) }
    }

    fun isPrimitiveDescriptor(descriptor: String): Boolean = descriptor in PRIMITIVE_DESCRIPTORS

    fun scanClassesDirs(classesDirs: Collection<File>): MixinFieldScanResult {
        val stateClassHierarchy = HashMap<String, Pair<String?, List<String>>>()
        val mixinFieldHits = TreeMap<String, MutableSet<MixinInjectedFieldViolation>>()
        val primitiveHits = TreeMap<String, MutableSet<String>>()
        val ssoStateReferences = ArrayList<Triple<String, String, String>>()
        var mixinCount = 0

        for (classesDir in classesDirs) {
            if (!classesDir.isDirectory) {
                continue
            }
            classesDir.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".class") }
                .forEach { classFile ->
                    val parsed = parseClassBytes(classFile.readBytes())
                    if (SSO_PRIVATE_OWNER_PREFIXES.any { parsed.internalName.startsWith(it) }) {
                        stateClassHierarchy[parsed.internalName] = parsed.superName to parsed.interfaces
                    }
                    if (!parsed.isMixin) {
                        return@forEach
                    }
                    mixinCount++
                    val dottedClass = parsed.internalName.replace('/', '.')
                    for (field in parsed.fields) {
                        if (field.isShadow || field.isSynthetic) {
                            continue
                        }
                        if (field.isStatic && field.isFinal) {
                            continue
                        }
                        if (field.isStatic) {
                            mixinFieldHits.computeIfAbsent(dottedClass) { TreeSet() }.add(
                                MixinInjectedFieldViolation(
                                    mixinClass = dottedClass,
                                    fieldName = field.name,
                                    descriptor = field.descriptor,
                                    isStatic = true,
                                    kind = MixinFieldViolationKind.STATIC_MUTABLE_FIELD
                                )
                            )
                            continue
                        }
                        if (isPrimitiveDescriptor(field.descriptor)) {
                            primitiveHits.computeIfAbsent(dottedClass) { TreeSet() }
                                .add("${field.descriptor} ${field.name}")
                            continue
                        }
                        if (isSsoPrivateObjectDescriptor(field.descriptor)) {
                            val owner = field.descriptor.substring(1, field.descriptor.length - 1)
                            ssoStateReferences.add(Triple(dottedClass, field.name, owner))
                            continue
                        }
                        mixinFieldHits.computeIfAbsent(dottedClass) { TreeSet() }.add(
                            MixinInjectedFieldViolation(
                                mixinClass = dottedClass,
                                fieldName = field.name,
                                descriptor = field.descriptor,
                                isStatic = false,
                                kind = MixinFieldViolationKind.EXTERNAL_TYPE_OR_ARRAY
                            )
                        )
                    }
                }
        }

        for ((mixinClass, fieldName, stateOwner) in ssoStateReferences) {
            val badAncestor = findForbiddenExternalAncestor(stateOwner, stateClassHierarchy)
            if (badAncestor != null) {
                mixinFieldHits.computeIfAbsent(mixinClass) { TreeSet() }.add(
                    MixinInjectedFieldViolation(
                        mixinClass = mixinClass,
                        fieldName = fieldName,
                        descriptor = "L$stateOwner;",
                        isStatic = false,
                        kind = MixinFieldViolationKind.STATE_CLASS_IMPLEMENTS_EXTERNAL_INTERFACE,
                        detail = badAncestor.replace('/', '.')
                    )
                )
            }
        }

        return MixinFieldScanResult(
            scannedMixinCount = mixinCount,
            violations = mixinFieldHits,
            primitiveFieldMixins = primitiveHits
        )
    }

    private fun findForbiddenExternalAncestor(
        startOwner: String,
        hierarchy: Map<String, Pair<String?, List<String>>>
    ): String? {
        val visited = HashSet<String>()
        val queue = ArrayDeque<String>()
        queue.add(startOwner)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!visited.add(current)) {
                continue
            }
            val entry = hierarchy[current] ?: continue
            val superName = entry.first
            if (superName != null && superName != "java/lang/Object") {
                if (isForbiddenStateAncestor(superName)) {
                    return superName
                }
                if (superName in hierarchy) {
                    queue.add(superName)
                }
            }
            for (iface in entry.second) {
                if (isForbiddenStateAncestor(iface)) {
                    return iface
                }
                if (iface in hierarchy) {
                    queue.add(iface)
                }
            }
        }
        return null
    }

    private fun isForbiddenStateAncestor(internalName: String): Boolean =
        internalName.startsWith("com/fs/")
            || internalName.startsWith("java/util/")
            || internalName in FORBIDDEN_STATE_INTERFACES

    internal data class ParsedField(
        val name: String,
        val descriptor: String,
        val isStatic: Boolean,
        val isFinal: Boolean,
        val isSynthetic: Boolean,
        val isShadow: Boolean
    )

    internal data class ParsedClass(
        val internalName: String,
        val superName: String?,
        val interfaces: List<String>,
        val isMixin: Boolean,
        val fields: List<ParsedField>
    )

    internal fun parseClassBytes(bytes: ByteArray): ParsedClass {
        var internalName = ""
        var superName: String? = null
        var interfaces: List<String> = emptyList()
        var isMixin = false
        val fields = ArrayList<ParsedField>()

        ClassReader(bytes).accept(object : ClassVisitor(Opcodes.ASM9) {
            override fun visit(
                version: Int,
                access: Int,
                name: String,
                signature: String?,
                superClass: String?,
                ifaces: Array<out String>?
            ) {
                internalName = name
                superName = superClass
                interfaces = ifaces?.toList() ?: emptyList()
            }

            override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                if (descriptor == MIXIN_ANNOTATION) {
                    isMixin = true
                }
                return null
            }

            override fun visitField(
                access: Int,
                name: String,
                descriptor: String,
                signature: String?,
                value: Any?
            ): FieldVisitor {
                var isShadow = false
                return object : FieldVisitor(Opcodes.ASM9) {
                    override fun visitAnnotation(annDesc: String, visible: Boolean): AnnotationVisitor? {
                        if (annDesc == SHADOW_ANNOTATION) {
                            isShadow = true
                        }
                        return null
                    }

                    override fun visitEnd() {
                        fields.add(
                            ParsedField(
                                name = name,
                                descriptor = descriptor,
                                isStatic = (access and Opcodes.ACC_STATIC) != 0,
                                isFinal = (access and Opcodes.ACC_FINAL) != 0,
                                isSynthetic = (access and Opcodes.ACC_SYNTHETIC) != 0,
                                isShadow = isShadow
                            )
                        )
                    }
                }
            }
        }, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)

        return ParsedClass(
            internalName = internalName,
            superName = superName,
            interfaces = interfaces,
            isMixin = isMixin,
            fields = fields
        )
    }
}

abstract class AuditMixinFieldsTask : DefaultTask() {
    @get:Nested
    abstract val moduleInputs: ListProperty<ModuleAuditInput>

    @get:Input
    abstract val failOnViolation: Property<Boolean>

    @get:OutputFile
    abstract val reportOutputFile: RegularFileProperty

    @TaskAction
    fun runAudit() {
        val allDirs = ArrayList<File>()
        for (input in moduleInputs.get().sortedBy { it.modulePath.get() }) {
            allDirs.addAll(input.classesDirs.files)
        }

        val scanResult = MixinFieldBytecodeScanner.scanClassesDirs(allDirs)
        val totalViolations = scanResult.violations.values.sumOf { it.size }
        val summary = "[mixin-field-audit] 已扫描 Mixin 类=${scanResult.scannedMixinCount}，" +
            "违规 Mixin 类=${scanResult.violations.size}（违规字段=${totalViolations}），" +
            "含基础类型注入字段的 Mixin 类=${scanResult.primitiveFieldMixins.size}"
        logger.lifecycle(summary)

        val reportFile = reportOutputFile.get().asFile
        reportFile.parentFile.mkdirs()
        reportFile.writeText(
            buildString {
                appendLine(summary)
                if (scanResult.violations.isNotEmpty()) {
                    appendLine("违规注入字段（禁止直接向目标类注入游戏类型、JDK/外部引用类型、数组或可变静态字段）：")
                    for ((mixinClass, fields) in scanResult.violations) {
                        appendLine("  - $mixinClass (${fields.size}):")
                        for (field in fields) {
                            val suffix = if (field.detail.isNotEmpty()) " [implements ${field.detail}]" else ""
                            val staticTag = if (field.isStatic) "static " else ""
                            appendLine("      [${field.kind}] $staticTag${field.descriptor} ${field.fieldName}$suffix")
                        }
                    }
                }
                if (scanResult.primitiveFieldMixins.isNotEmpty()) {
                    appendLine("纯基础类型注入字段（供参考审查）：")
                    for ((mixinClass, fields) in scanResult.primitiveFieldMixins) {
                        appendLine("  - $mixinClass (${fields.size}): ${fields.joinToString(", ")}")
                    }
                }
            }
        )

        if (failOnViolation.get() && scanResult.violations.isNotEmpty()) {
            val message = buildString {
                appendLine("Mixin 注入字段审计未通过：请将状态字段封装进 SSO 私有状态类（github.kasuminova.* / ssoptimizer.*），不要把游戏类型、JDK 引用类型、数组或可变静态字段直接注入目标类：")
                for ((mixinClass, fields) in scanResult.violations) {
                    val sample = fields.take(6).joinToString("; ") {
                        val extra = if (it.detail.isNotEmpty()) " (implements ${it.detail})" else ""
                        "${it.kind}:${it.descriptor} ${it.fieldName}$extra"
                    }
                    val more = if (fields.size > 6) " (+${fields.size - 6} more)" else ""
                    appendLine("  - $mixinClass [$sample$more]")
                }
                appendLine("完整报告：${reportFile.absolutePath}")
            }
            throw GradleException(message.trimEnd())
        }
    }
}
