package sso

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.TreeMap
import java.util.TreeSet

data class GlCallSite(
    val sourceClass: String,
    val sourceMethod: String,
    val targetOwner: String,
    val targetMember: String
) : Comparable<GlCallSite> {
    override fun compareTo(other: GlCallSite): Int =
        compareValuesBy(this, other, GlCallSite::sourceClass, GlCallSite::sourceMethod, GlCallSite::targetOwner, GlCallSite::targetMember)

    fun format(): String = "$sourceClass#$sourceMethod -> $targetOwner.$targetMember"
}

object GlCallBytecodeScanner {
    private val TARGET_PREFIXES = listOf(
        "org/lwjgl/opengl/",
        "org/lwjgl/util/glu/"
    )

    fun scanClassesDir(classesDir: File): Map<String, Set<GlCallSite>> =
        scanClassesDir(classesDir, TARGET_PREFIXES)

    fun scanClassesDir(classesDir: File, prefixes: List<String>): Map<String, Set<GlCallSite>> {
        if (!classesDir.isDirectory) {
            return emptyMap()
        }
        val hits = TreeMap<String, MutableSet<GlCallSite>>()
        classesDir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".class") }
            .forEach { classFile ->
                val classHits = scanClassBytes(classFile.readBytes(), prefixes)
                if (classHits.isNotEmpty()) {
                    val topLevel = topLevelClassName(classHits.first().sourceClass)
                    hits.computeIfAbsent(topLevel) { TreeSet() }.addAll(classHits)
                }
            }
        return hits
    }

    fun scanClassBytes(bytes: ByteArray): List<GlCallSite> =
        scanClassBytes(bytes, TARGET_PREFIXES)

    fun scanClassBytes(bytes: ByteArray, prefixes: List<String>): List<GlCallSite> {
        val result = mutableListOf<GlCallSite>()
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
                        if (matchesAnyPrefix(owner, prefixes)) {
                            result.add(GlCallSite(currentClass, name, owner.replace('/', '.'), methodName))
                        }
                    }

                    override fun visitFieldInsn(opcode: Int, owner: String, fieldName: String, desc: String) {
                        if (matchesAnyPrefix(owner, prefixes)) {
                            result.add(GlCallSite(currentClass, name, owner.replace('/', '.'), fieldName))
                        }
                    }

                    override fun visitInvokeDynamicInsn(
                        indName: String,
                        desc: String,
                        bsmHandle: Handle,
                        vararg bsmArgs: Any
                    ) {
                        inspectBootstrapArg(currentClass, name, bsmHandle, prefixes, result)
                        for (arg in bsmArgs) {
                            inspectBootstrapArg(currentClass, name, arg, prefixes, result)
                        }
                    }

                    override fun visitLdcInsn(value: Any?) {
                        if (value is ConstantDynamic || value is Handle) {
                            inspectBootstrapArg(currentClass, name, value, prefixes, result)
                        }
                    }
                }
            }
        }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        return result
    }

    private fun inspectBootstrapArg(
        currentClass: String,
        methodName: String,
        arg: Any?,
        prefixes: List<String>,
        out: MutableList<GlCallSite>
    ) {
        when (arg) {
            is Handle -> {
                if (matchesAnyPrefix(arg.owner, prefixes)) {
                    out.add(GlCallSite(currentClass, methodName, arg.owner.replace('/', '.'), arg.name))
                }
            }
            is ConstantDynamic -> {
                inspectBootstrapArg(currentClass, methodName, arg.bootstrapMethod, prefixes, out)
                for (i in 0 until arg.bootstrapMethodArgumentCount) {
                    inspectBootstrapArg(currentClass, methodName, arg.getBootstrapMethodArgument(i), prefixes, out)
                }
            }
        }
    }

    fun isTrackedGlOwner(internalOwner: String): Boolean =
        matchesAnyPrefix(internalOwner, TARGET_PREFIXES)

    private fun matchesAnyPrefix(internalOwner: String, prefixes: List<String>): Boolean =
        prefixes.any { internalOwner.startsWith(it) }

    fun topLevelClassName(fqcn: String): String {
        val dollarIndex = fqcn.indexOf('$')
        return if (dollarIndex >= 0) fqcn.substring(0, dollarIndex) else fqcn
    }
}
