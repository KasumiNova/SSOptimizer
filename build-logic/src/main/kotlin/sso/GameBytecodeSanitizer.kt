package sso

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.JSRInlinerAdapter
import org.objectweb.asm.commons.Remapper
import org.objectweb.asm.tree.ClassNode
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap

/**
 * 清洗重映射后游戏类中的非法 JVM 成员标识符、内部类属性与旧版 JSR 指令。
 * 成员名清洗算法与 sso-remap BytecodeRepair 及 sso-obf ObfClasses 保持一致。
 */
internal object GameBytecodeSanitizer {
    private val lowerHex: HexFormat = HexFormat.of()

    fun memberName(name: String, isMethod: Boolean): String {
        if (!isInvalidName(name, isMethod)) {
            return name
        }
        return "\$sso$" + sha256Hex(name)
    }

    fun isInvalidName(name: String, isMethod: Boolean): Boolean {
        if (isMethod && (name == "<init>" || name == "<clinit>")) {
            return false
        }
        if (name.isEmpty()) {
            return true
        }
        for (i in 0 until name.length) {
            val c = name[i]
            if (c == '.' || c == ';' || c == '[' || c == '/' || (isMethod && (c == '<' || c == '>'))) {
                return true
            }
        }
        return false
    }

    fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return lowerHex.formatHex(digest.digest(value.toByteArray(StandardCharsets.UTF_8)))
    }

    fun sanitize(original: ByteArray, hierarchy: SimpleClassHierarchy): ByteArray {
        val reader = ClassReader(original)
        val inputVersion = reader.readUnsignedShort(6)
        val node = ClassNode()
        val remapper = SanitizeRemapper()
        val readFlags = if (inputVersion <= Opcodes.V1_5) ClassReader.SKIP_FRAMES else 0
        reader.accept(ClassRemapper(node, remapper), readFlags)

        var changed = remapper.changed || inputVersion <= Opcodes.V1_5

        for (method in node.methods) {
            method.localVariables?.forEach { local ->
                if (isInvalidName(local.name, false)) {
                    local.name = "local${local.index}"
                    changed = true
                }
            }
            method.parameters?.forEach { param ->
                if (param.name != null && isInvalidName(param.name, false)) {
                    param.name = null
                    changed = true
                }
            }
        }

        checkUniqueMembers(node.name, "字段", node.fields) { "${it.name}:${it.desc}" to "${it.name}${it.desc}" }
        checkUniqueMembers(node.name, "方法", node.methods) { "${it.name}:${it.desc}" to "${it.name}${it.desc}" }

        for (inner in node.innerClasses) {
            if (inner.innerName == null) {
                continue
            }
            val dollar = inner.name.lastIndexOf('$')
            val slash = inner.name.lastIndexOf('/')
            if (dollar > slash) {
                val expectedOuter = inner.name.substring(0, dollar)
                val expectedInner = inner.name.substring(dollar + 1)
                if (inner.outerName != expectedOuter || inner.innerName != expectedInner) {
                    inner.outerName = expectedOuter
                    inner.innerName = expectedInner
                    changed = true
                }
            } else {
                val expectedInner = inner.name.substring(slash + 1)
                if (inner.innerName != expectedInner) {
                    inner.innerName = expectedInner
                    changed = true
                }
            }
        }

        if (!changed) {
            return original
        }

        val writerFlags = if (inputVersion <= Opcodes.V1_5) ClassWriter.COMPUTE_FRAMES else 0
        val writer = object : ClassWriter(writerFlags) {
            override fun getCommonSuperClass(type1: String, type2: String): String {
                return hierarchy.commonSuperClass(type1, type2)
            }
        }
        if (inputVersion <= Opcodes.V1_5) {
            node.accept(object : ClassVisitor(Opcodes.ASM9, writer) {
                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?
                ): MethodVisitor {
                    return JSRInlinerAdapter(
                        super.visitMethod(access, name, descriptor, signature, exceptions),
                        access,
                        name,
                        descriptor,
                        signature,
                        exceptions
                    )
                }
            })
        } else {
            node.accept(writer)
        }
        return writer.toByteArray()
    }

    private inline fun <T> checkUniqueMembers(
        ownerName: String,
        kind: String,
        members: List<T>,
        keyAndLabel: (T) -> Pair<String, String>
    ) {
        val seen = HashSet<String>(members.size * 2)
        for (member in members) {
            val (key, label) = keyAndLabel(member)
            if (!seen.add(key)) {
                throw IllegalArgumentException("清洗后${kind}冲突：$ownerName.$label")
            }
        }
    }

    private class SanitizeRemapper : Remapper(Opcodes.ASM9) {
        var changed: Boolean = false

        private fun apply(name: String, isMethod: Boolean): String {
            val fixed = memberName(name, isMethod)
            if (fixed != name) {
                changed = true
            }
            return fixed
        }

        override fun mapMethodName(owner: String, name: String, descriptor: String): String = apply(name, true)
        override fun mapFieldName(owner: String, name: String, descriptor: String): String = apply(name, false)
        override fun mapInvokeDynamicMethodName(
            name: String,
            descriptor: String,
            bootstrapMethodHandle: Handle?,
            vararg bootstrapMethodArguments: Any?
        ): String = apply(name, true)

        override fun mapRecordComponentName(owner: String, name: String, descriptor: String): String = apply(name, false)
        override fun mapAnnotationAttributeName(descriptor: String, name: String?): String? =
            if (name == null) null else apply(name, true)
    }
}

internal class SimpleClassHierarchy {
    private data class TypeInfo(val superName: String?, val interfaces: List<String>, val isInterface: Boolean)

    private val types = ConcurrentHashMap<String, TypeInfo>()

    fun addClassBytes(bytes: ByteArray) {
        val reader = ClassReader(bytes)
        val isInterface = (reader.access and Opcodes.ACC_INTERFACE) != 0
        types.putIfAbsent(
            reader.className,
            TypeInfo(reader.superName, reader.interfaces.toList(), isInterface)
        )
    }

    fun commonSuperClass(left: String, right: String): String {
        if (left == right) {
            return left
        }
        if (left == "java/lang/Object" || right == "java/lang/Object") {
            return "java/lang/Object"
        }
        if (isAssignableFrom(left, right)) {
            return left
        }
        if (isAssignableFrom(right, left)) {
            return right
        }
        if (isInterface(left) || isInterface(right)) {
            return "java/lang/Object"
        }
        val ancestors = HashSet<String>()
        var cur: String? = left
        while (cur != null && ancestors.add(cur)) {
            cur = superOf(cur)
        }
        cur = right
        val visited = HashSet<String>()
        while (cur != null && visited.add(cur)) {
            if (cur in ancestors) {
                return cur
            }
            cur = superOf(cur)
        }
        return "java/lang/Object"
    }

    private fun isAssignableFrom(target: String, source: String): Boolean {
        if (target == source || target == "java/lang/Object") {
            return true
        }
        val queue = ArrayDeque<String>()
        val visited = HashSet<String>()
        queue.add(source)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!visited.add(current)) {
                continue
            }
            if (current == target) {
                return true
            }
            val info = lookup(current) ?: continue
            if (info.superName != null) {
                queue.add(info.superName)
            }
            queue.addAll(info.interfaces)
        }
        return false
    }

    private fun isInterface(name: String): Boolean = lookup(name)?.isInterface ?: false

    private fun superOf(name: String): String? = lookup(name)?.superName

    private fun lookup(name: String): TypeInfo? {
        types[name]?.let { return it }
        val stream = ClassLoader.getPlatformClassLoader().getResourceAsStream("$name.class")
            ?: ClassLoader.getSystemClassLoader().getResourceAsStream("$name.class")
            ?: return null
        return stream.use { input ->
            val reader = ClassReader(input.readAllBytes())
            val info = TypeInfo(
                reader.superName,
                reader.interfaces.toList(),
                (reader.access and Opcodes.ACC_INTERFACE) != 0
            )
            types.putIfAbsent(name, info)
            info
        }
    }
}
