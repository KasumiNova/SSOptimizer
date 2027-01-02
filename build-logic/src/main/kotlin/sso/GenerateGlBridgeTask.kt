package sso

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.io.File
import java.util.TreeSet
import java.util.zip.ZipFile

abstract class GenerateGlBridgeTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val lwjglJar: RegularFileProperty

    @get:Input
    abstract val handwrittenClasses: SetProperty<String>

    @get:OutputDirectory
    abstract val outputJavaDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputResourceDir: DirectoryProperty

    private data class MethodKey(
        val name: String,
        val params: List<String>
    )

    private data class MethodInfo(
        val declaringOwner: String,
        val name: String,
        val ret: String,
        val params: List<String>,
        val hasThrows: Boolean
    ) {

        val key: MethodKey get() = MethodKey(name, params)

    }

    private data class ClassInfo(
        val name: String,
        val superName: String?,
        val methods: MutableList<MethodInfo> = mutableListOf()
    )

    @TaskAction
    fun generate() {
        val jarFile = lwjglJar.get().asFile
        if (!jarFile.isFile) {
            throw GradleException("lwjgl.jar 不存在：${jarFile.absolutePath}")
        }

        val infos = readLwjglClasses(jarFile)
        val targets = linkedMapOf<String, List<MethodInfo>>()
        for (name in infos.keys.sorted()) {
            if (name in EXCLUDED) continue
            val merged = mergeMethods(infos.getValue(name), infos)
            if (merged.isNotEmpty()) {
                for (method in infos.getValue(name).methods) {
                    if (method.hasThrows) {
                        throw GradleException("生成集内出现 throws 方法：$name.${method.name}")
                    }
                }
                targets[name] = merged
            }
        }

        val handwritten = handwrittenClasses.get()
        val javaPkgDir = File(outputJavaDir.get().asFile, BRIDGE_PACKAGE_PATH)
        javaPkgDir.mkdirs()

        val generatedFiles = hashSetOf<File>()
        for ((name, methods) in targets) {
            val isHandwritten = name in handwritten
            val kept = methods.mapNotNull { method ->
                val category = classify(name, method)
                if (category == "skip_glsync") null else method to category
            }.sortedWith(
                compareBy<Pair<MethodInfo, String>>({ it.first.name }, { it.first.params.size })
                    .thenComparator { a, b -> compareStringLists(a.first.params, b.first.params) }
            )
            val fileName = if (isHandwritten) "${name}Gen.java" else "$name.java"
            val targetFile = File(javaPkgDir, fileName)
            generatedFiles.add(targetFile)
            val content = renderClass(name, kept, isHandwritten)
            if (!targetFile.isFile || targetFile.readText(Charsets.UTF_8) != content) {
                targetFile.writeText(content, Charsets.UTF_8)
            }
        }

        val outRoot = outputJavaDir.get().asFile
        outRoot.walkBottomUp().forEach { existing ->
            if (existing == outRoot) {
                return@forEach
            }
            if (existing.isFile && existing.name.endsWith(".java") && existing !in generatedFiles) {
                existing.delete()
            } else if (existing.isDirectory && existing.list().isNullOrEmpty()) {
                existing.delete()
            }
        }

        val mirrored = TreeSet<String>(targets.keys)
        mirrored.addAll(INFRA_HANDWRITTEN)
        val mirrorListFile = File(outputResourceDir.get().asFile, "META-INF/ssoptimizer-gl-mirrors.list")
        mirrorListFile.parentFile.mkdirs()
        mirrorListFile.writeText(mirrored.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
    }

    private fun readLwjglClasses(jarFile: File): Map<String, ClassInfo> {
        val infos = hashMapOf<String, ClassInfo>()
        ZipFile(jarFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val entryName = entry.name
                if (!entryName.startsWith(LWJGL_PREFIX) || !entryName.endsWith(".class") || '$' in entryName) {
                    continue
                }
                val simpleName = entryName.substring(LWJGL_PREFIX.length, entryName.length - ".class".length)
                zip.getInputStream(entry).use { input ->
                    val reader = ClassReader(input)
                    var parsedSuper: String? = null
                    val methods = mutableListOf<MethodInfo>()
                    reader.accept(
                        object : ClassVisitor(Opcodes.ASM9) {

                            override fun visit(
                                version: Int,
                                access: Int,
                                name: String,
                                signature: String?,
                                superName: String?,
                                interfaces: Array<out String>?
                            ) {
                                if (superName != null && superName.startsWith(LWJGL_PREFIX)) {
                                    parsedSuper = superName.substring(LWJGL_PREFIX.length)
                                }
                            }

                            override fun visitMethod(
                                access: Int,
                                name: String,
                                descriptor: String,
                                signature: String?,
                                exceptions: Array<out String>?
                            ): MethodVisitor? {
                                val isPublicStatic = (access and Opcodes.ACC_PUBLIC) != 0 &&
                                    (access and Opcodes.ACC_STATIC) != 0
                                val isSyntheticOrBridge = (access and (Opcodes.ACC_SYNTHETIC or Opcodes.ACC_BRIDGE)) != 0
                                if (isPublicStatic && !isSyntheticOrBridge && name != "<clinit>") {
                                    val methodType = Type.getMethodType(descriptor)
                                    val ret = formatJavaType(methodType.returnType)
                                    val params = methodType.argumentTypes.map { formatJavaType(it) }
                                    methods.add(MethodInfo(simpleName, name, ret, params, !exceptions.isNullOrEmpty()))
                                }
                                return null
                            }

                        },
                        ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES
                    )
                    infos[simpleName] = ClassInfo(simpleName, parsedSuper, methods)
                }
            }
        }
        return infos
    }

    private fun mergeMethods(info: ClassInfo, infos: Map<String, ClassInfo>): List<MethodInfo> {
        val merged = linkedMapOf<MethodKey, MethodInfo>()
        var current: ClassInfo? = info
        while (current != null) {
            for (method in current.methods) {
                merged.putIfAbsent(method.key, method)
            }
            current = current.superName?.let { infos[it] }
        }
        return merged.values.toList()
    }

    private fun classify(owner: String, method: MethodInfo): String {
        PROGRAM_OPERATIONS[owner to method.name]?.let { return it }
        val types = method.params
        if (GLSYNC_TYPE in types || method.ret == GLSYNC_TYPE) {
            return "skip_glsync"
        }
        if ((method.name == "glBindBuffer" || method.name == "glBindBufferARB") &&
            types == listOf("int", "int") && method.ret == "void"
        ) {
            return "command_bind_buffer"
        }
        if ((method.name == "glDeleteBuffers" || method.name == "glDeleteBuffersARB") && method.ret == "void") {
            if (types == listOf("int")) return "command_delete_buffer"
            if (types == listOf("java.nio.IntBuffer")) return "snapshot_delete_buffer"
        }
        val buffers = types.filter { it in BUFFER_TYPES }
        val callbacks = types.filter { it in CALLBACK_TYPES }
        if (method.ret == "void") {
            if (buffers.isEmpty()) {
                if (callbacks.isNotEmpty()) return "command_callback"
                if ("java.lang.CharSequence[]" in types) return "command_string_array"
                return if (types.any { it in STRING_TYPES }) "command_string" else "command"
            }
            if (buffers.size == 1 && callbacks.isEmpty()) {
                val buf = buffers[0]
                val othersOk = types.all { it in SCALAR_TYPES || it in STRING_TYPES || it in BUFFER_TYPES }
                if (othersOk) {
                    if (method.name.startsWith("glGet")) {
                        return if (buf in FILL_METHOD) "get_fill" else "passthrough"
                    }
                    if (method.name.startsWith("glGen") || method.name.startsWith("glCreate")) {
                        return "gen_resource"
                    }
                    if (method.name.startsWith("glRead")) {
                        return "passthrough"
                    }
                    if (buf == "java.nio.LongBuffer") {
                        return "downgrade_longbuffer"
                    }
                    return "snapshot"
                }
            }
            return "passthrough"
        }
        if (RESOURCE_GET_RE.containsMatchIn(method.name)) {
            return "resource_get"
        }
        return "value_get"
    }

    private fun renderMethod(owner: String, method: MethodInfo, category: String): String {
        val paramsDecl = method.params.mapIndexed { i, t -> "$t p$i" }.joinToString(", ")
        val args = method.params.indices.joinToString(", ") { "p$it" }
        val real = "org.lwjgl.opengl.${method.declaringOwner}.${method.name}"
        val sig = "public static ${method.ret} ${method.name}($paramsDecl)"
        renderSpecialMethod(owner, method, sig, real, args)?.let { return it }
        val sb = StringBuilder()
        sb.append("    ").append(sig).append(" {\n")
        when (category) {
            "program_create", "program_create_linked" -> {
                val register = if (category == "program_create") "created" else "createdLinked"
                sb.append("        final int program = BridgeSupport.blockingGetResource(() -> UniformLookup.$register($real($args)));\n")
                sb.append("        if (program > 0) {\n")
                sb.append("            BridgeSupport.simulatedState().onCreateProgram(program);\n")
                sb.append("            BridgeSupport.onSharedProgramCreated(program);\n")
                sb.append("        }\n")
                sb.append("        return program;\n")
            }

            "uniform_location" -> {
                val lookup = if (owner == "ARBShaderObjects") "arb" else "core"
                sb.append("        return UniformLookup.$lookup($args);\n")
            }

            "program_link" -> {
                val arb = if (owner == "ARBShaderObjects") "true" else "false"
                sb.append("        UniformLookup.link(p0, () -> $real(p0), $arb);\n")
            }

            "program_delete" -> {
                if (owner == "ARBShaderObjects") {
                    sb.append("        final github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState sim = BridgeSupport.simulatedState();\n")
                    sb.append("        sim.onDeleteProgram(p0);\n")
                    sb.append("        if (!sim.isProgram(p0)) {\n")
                    sb.append("            BridgeSupport.onSharedProgramDeleted(p0);\n")
                    sb.append("        }\n")
                }
                sb.append("        UniformLookup.delete(p0, () -> $real(p0));\n")
            }

            "program_binary" -> {
                sb.append("        UniformLookup.binary(p0, p2, snapshot -> $real(p0, p1, snapshot));\n")
            }

            "command_bind_buffer" -> {
                val isCore = method.name == "glBindBuffer"
                val arrayConst = if (isCore) {
                    "org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER"
                } else {
                    "org.lwjgl.opengl.ARBVertexBufferObject.GL_ARRAY_BUFFER_ARB"
                }
                val elemConst = if (isCore) {
                    "org.lwjgl.opengl.GL15.GL_ELEMENT_ARRAY_BUFFER"
                } else {
                    "org.lwjgl.opengl.ARBVertexBufferObject.GL_ELEMENT_ARRAY_BUFFER_ARB"
                }
                sb.append("        github.kasuminova.flare2d.bridge.opengl.memory.BufferMapEmulator.onBindBuffer(p0, p1);\n")
                sb.append("        BridgeSupport.simulatedState().onBindBuffer(p0, p1);\n")
                sb.append("        final String recordThread;\n")
                sb.append("        if (p0 == $arrayConst) {\n")
                sb.append("            BridgeSupport.pointerState().setArrayBufferBinding(p1);\n")
                sb.append("            recordThread = Thread.currentThread().getName();\n")
                sb.append("        } else {\n")
                sb.append("            recordThread = null;\n")
                sb.append("        }\n")
                sb.append("        BridgeSupport.enqueue(() -> {\n")
                sb.append("            $real($args);\n")
                sb.append("            if (p0 == $arrayConst) {\n")
                sb.append("                BridgeSupport.executedArrayBufferBinding(p1, \"$owner\", recordThread);\n")
                sb.append("            } else if (p0 == $elemConst) {\n")
                sb.append("                BridgeSupport.onExecutedBindElementArrayBuffer(p1);\n")
                sb.append(
                    "            } else if (p0 == org.lwjgl.opengl.GL31.GL_UNIFORM_BUFFER || p0 == org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER) {\n"
                )
                sb.append("                BridgeSupport.onExecutedBindGenericBuffer(p0, p1);\n")
                sb.append("            }\n")
                sb.append("        });\n")
            }

            "command_delete_buffer" -> {
                sb.append("        github.kasuminova.flare2d.bridge.opengl.memory.BufferMapEmulator.onDeleteBuffer(p0);\n")
                sb.append("        BridgeSupport.simulatedState().onDeleteBuffer(p0);\n")
                sb.append("        BridgeSupport.pointerState().onDeleteBuffer(p0);\n")
                sb.append("        final String recordThread = Thread.currentThread().getName();\n")
                sb.append("        BridgeSupport.enqueue(() -> {\n")
                sb.append("            $real($args);\n")
                sb.append("            if (BridgeSupport.executedArrayBufferBinding() == p0) {\n")
                sb.append("                BridgeSupport.executedArrayBufferBinding(0, \"$owner.${method.name}\", recordThread);\n")
                sb.append("            }\n")
                sb.append("            BridgeSupport.onExecutedDeleteBuffer(p0);\n")
                sb.append("        });\n")
            }

            "snapshot_delete_buffer" -> {
                sb.append("        for (int i = p0.position(), lim = p0.limit(); i < lim; i++) {\n")
                sb.append("            final int id = p0.get(i);\n")
                sb.append("            github.kasuminova.flare2d.bridge.opengl.memory.BufferMapEmulator.onDeleteBuffer(id);\n")
                sb.append("            BridgeSupport.simulatedState().onDeleteBuffer(id);\n")
                sb.append("            BridgeSupport.pointerState().onDeleteBuffer(id);\n")
                sb.append("        }\n")
                sb.append("        final String recordThread = Thread.currentThread().getName();\n")
                sb.append("        BridgeSupport.enqueueSnapshot(p0, snapshot -> {\n")
                sb.append("            final java.nio.IntBuffer view = snapshot.asIntBuffer();\n")
                sb.append("            final int count = view.remaining();\n")
                sb.append("            $real(view);\n")
                sb.append("            for (int i = 0; i < count; i++) {\n")
                sb.append("                final int id = view.get(i);\n")
                sb.append("                if (BridgeSupport.executedArrayBufferBinding() == id) {\n")
                sb.append("                    BridgeSupport.executedArrayBufferBinding(0, \"$owner.${method.name}\", recordThread);\n")
                sb.append("                }\n")
                sb.append("                BridgeSupport.onExecutedDeleteBuffer(id);\n")
                sb.append("            }\n")
                sb.append("        });\n")
            }

            "command", "command_string", "command_callback" -> {
                invalidateBeforeEnqueue(method.name)?.let { sb.append("        ").append(it).append('\n') }
                sb.append("        BridgeSupport.enqueue(() -> $real($args));\n")
            }

            "command_string_array" -> {
                val idx = method.params.indexOf("java.lang.CharSequence[]")
                val callArgs = method.params.indices.joinToString(", ") { i -> if (i == idx) "copy" else "p$i" }
                sb.append("        final java.lang.CharSequence[] copy = p$idx == null ? null : p$idx.clone();\n")
                sb.append("        BridgeSupport.enqueue(() -> $real($callArgs));\n")
            }

            "get_fill" -> {
                val bufIdx = method.params.indexOfFirst { it in BUFFER_TYPES }
                val fill = FILL_METHOD.getValue(method.params[bufIdx])
                val fillArgs = method.params.indices.joinToString(", ") { i -> if (i == bufIdx) "buf" else "p$i" }
                sb.append("        BridgeSupport.blockingWait(() -> GetBufferFill.$fill(p$bufIdx, 16, buf -> $real($fillArgs)));\n")
            }

            "gen_resource" -> {
                sb.append("        BridgeSupport.blockingWaitResource(() -> $real($args));\n")
            }

            "snapshot" -> {
                val bufIdx = method.params.indexOfFirst { it in BUFFER_TYPES }
                val bufType = method.params[bufIdx]
                val view = if (bufType == "java.nio.ByteBuffer") "snapshot" else "snapshot.${SNAPSHOT_VIEW.getValue(bufType)}"
                val nullArgs = method.params.indices.joinToString(", ") { i -> if (i == bufIdx) "($bufType) null" else "p$i" }
                val snapArgs = method.params.indices.joinToString(", ") { i -> if (i == bufIdx) view else "p$i" }
                sb.append("        if (p$bufIdx == null) {\n")
                sb.append("            BridgeSupport.enqueue(() -> $real($nullArgs));\n")
                sb.append("        } else {\n")
                sb.append("            BridgeSupport.enqueueSnapshot(p$bufIdx, snapshot -> $real($snapArgs));\n")
                sb.append("        }\n")
            }

            "passthrough", "downgrade_longbuffer" -> {
                sb.append("        BridgeSupport.blockingWait(() -> $real($args));\n")
            }

            "resource_get" -> {
                sb.append("        return BridgeSupport.blockingGetResource(() -> $real($args));\n")
            }

            "value_get" -> {
                sb.append("        return BridgeSupport.blockingGet(() -> $real($args));\n")
            }

            else -> throw GradleException("未知 GL Bridge 分类：$category")
        }
        sb.append("    }")
        return sb.toString()
    }

    private fun invalidateBeforeEnqueue(methodName: String): String? = when (methodName) {
        "glBlendFuncIndexedAMD", "glBlendFuncSeparateIndexedAMD",
        "glBlendFuncSeparateiARB", "glBlendFunciARB", "glBlendFuncSeparateEXT" ->
            "BridgeSupport.invalidateStateBlend();"

        "glBindMultiTextureEXT" ->
            "BridgeSupport.invalidateStateTex2d();"

        "glDisableIndexedEXT", "glEnableIndexedEXT" ->
            "BridgeSupport.invalidateStateCap(p0);"

        "glColorMaskIndexedEXT" ->
            "BridgeSupport.invalidateStateColorMask();"

        else -> null
    }

    private fun renderSpecialMethod(owner: String, method: MethodInfo, sig: String, real: String, args: String): String? {
        val m = method.name
        val params = method.params
        return when {
            m == "glMemoryBarrier" && params == listOf("int") && method.ret == "void" -> """
                |    $sig {
                |        if (BridgeSupport.recordingContext().auxNative) {
                |            BridgeSupport.runAuxSyncGl("glMemoryBarrier", () -> $real(p0));
                |            return;
                |        }
                |        BridgeSupport.enqueue(() -> $real(p0));
                |    }
            """.trimMargin()

            m == "glCreateVertexArrays" && params.isEmpty() && method.ret == "int" -> """
                |    $sig {
                |        final int vao = BridgeSupport.blockingGetResource(() -> $real());
                |        if (vao > 0) {
                |            BridgeSupport.simulatedState().onGenVertexArray(vao);
                |        }
                |        return vao;
                |    }
            """.trimMargin()

            m == "glCreateVertexArrays" && params == listOf("java.nio.IntBuffer") -> """
                |    $sig {
                |        final int base = p0.position();
                |        final int count = p0.remaining();
                |        BridgeSupport.blockingWaitResource(() -> $real(p0));
                |        final github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState state = BridgeSupport.simulatedState();
                |        for (int i = base; i < base + count; i++) {
                |            state.onGenVertexArray(p0.get(i));
                |        }
                |    }
            """.trimMargin()

            m == "glVertexArrayElementBuffer" && params == listOf("int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onVertexArrayElementBuffer(p0, p1);
                |        BridgeSupport.enqueue(() -> $real(p0, p1));
                |    }
            """.trimMargin()

            (m == "glBindVertexArray" || m == "glBindVertexArrayAPPLE") && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindVertexArray(p0);
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0);
                |            BridgeSupport.onExecutedBindVertexArray(p0);
                |        });
                |    }
            """.trimMargin()

            (m == "glDeleteVertexArrays" || m == "glDeleteVertexArraysAPPLE") && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDeleteVertexArray(p0);
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0);
                |            BridgeSupport.onExecutedDeleteVertexArray(p0);
                |        });
                |    }
            """.trimMargin()

            (m == "glDeleteVertexArrays" || m == "glDeleteVertexArraysAPPLE") && params == listOf("java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDeleteVertexArrays(p0);
                |        BridgeSupport.enqueueSnapshot(p0, snapshot -> {
                |            final java.nio.IntBuffer view = snapshot.asIntBuffer();
                |            final int count = view.remaining();
                |            $real(view);
                |            for (int i = 0; i < count; i++) {
                |                BridgeSupport.onExecutedDeleteVertexArray(view.get(i));
                |            }
                |        });
                |    }
            """.trimMargin()

            (m == "glDeleteFramebuffers" || m == "glDeleteFramebuffersEXT") && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDeleteFramebuffer(p0);
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0);
                |            BridgeSupport.onExecutedDeleteFramebuffer(p0);
                |        });
                |    }
            """.trimMargin()

            (m == "glDeleteFramebuffers" || m == "glDeleteFramebuffersEXT") && params == listOf("java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDeleteFramebuffers(p0);
                |        BridgeSupport.enqueueSnapshot(p0, snapshot -> {
                |            final java.nio.IntBuffer view = snapshot.asIntBuffer();
                |            final int count = view.remaining();
                |            $real(view);
                |            for (int i = 0; i < count; i++) {
                |                BridgeSupport.onExecutedDeleteFramebuffer(view.get(i));
                |            }
                |        });
                |    }
            """.trimMargin()

            (m == "glBindBufferBase" || m == "glBindBufferBaseEXT" || m == "glBindBufferBaseNV") &&
                params == listOf("int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindBufferBase(p0, p1, p2);
                |        if (p0 == org.lwjgl.opengl.GL31.GL_UNIFORM_BUFFER || p0 == org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER) {
                |            github.kasuminova.flare2d.bridge.opengl.memory.BufferMapEmulator.onBindBuffer(p0, p2);
                |        }
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1, p2);
                |            if (p0 == org.lwjgl.opengl.GL31.GL_UNIFORM_BUFFER || p0 == org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER) {
                |                BridgeSupport.onExecutedBindGenericBuffer(p0, p2);
                |            }
                |        });
                |    }
            """.trimMargin()

            (m == "glBindBufferRange" || m == "glBindBufferRangeEXT" || m == "glBindBufferRangeNV") &&
                params == listOf("int", "int", "int", "long", "long") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindBufferRange(p0, p1, p2, p3, p4);
                |        if (p0 == org.lwjgl.opengl.GL31.GL_UNIFORM_BUFFER || p0 == org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER) {
                |            github.kasuminova.flare2d.bridge.opengl.memory.BufferMapEmulator.onBindBuffer(p0, p2);
                |        }
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1, p2, p3, p4);
                |            if (p0 == org.lwjgl.opengl.GL31.GL_UNIFORM_BUFFER || p0 == org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER) {
                |                BridgeSupport.onExecutedBindGenericBuffer(p0, p2);
                |            }
                |        });
                |    }
            """.trimMargin()

            (m == "glBindBufferOffsetEXT" || m == "glBindBufferOffsetNV") &&
                params == listOf("int", "int", "int", "long") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindBufferOffset(p0, p1, p2, p3);
                |        BridgeSupport.enqueue(() -> $real(p0, p1, p2, p3));
                |    }
            """.trimMargin()

            m == "glBindBuffersBase" && params == listOf("int", "int", "int", "java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindBuffersBase(p0, p1, p2, p3);
                |        if (p3 == null) {
                |            BridgeSupport.enqueue(() -> $real(p0, p1, p2, (java.nio.IntBuffer) null));
                |        } else {
                |            BridgeSupport.enqueueSnapshot(p3, snapshot -> $real(p0, p1, p2, snapshot.asIntBuffer()));
                |        }
                |    }
            """.trimMargin()

            m == "glBindBuffersRange" && params == listOf(
                "int",
                "int",
                "int",
                "java.nio.IntBuffer",
                "org.lwjgl.PointerBuffer",
                "org.lwjgl.PointerBuffer"
            ) -> """
                |    $sig {
                |        GlStateQueries.enqueueBindBuffersRange(p0, p1, p2, p3, p4, p5,
                |                org.lwjgl.opengl.${method.declaringOwner}::${method.name});
                |    }
            """.trimMargin()

            (m == "glBindImageTexture" || m == "glBindImageTextureEXT") &&
                params == listOf("int", "int", "int", "boolean", "int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindImageTexture(p0, p1, p2, p3, p4, p5, p6);
                |        BridgeSupport.enqueue(() -> $real($args));
                |    }
            """.trimMargin()

            m == "glBindImageTextures" && params == listOf("int", "int", "java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindImageTextures(p0, p1, p2);
                |        if (p2 == null) {
                |            BridgeSupport.enqueue(() -> $real(p0, p1, (java.nio.IntBuffer) null));
                |        } else {
                |            BridgeSupport.enqueueSnapshot(p2, snapshot -> $real(p0, p1, snapshot.asIntBuffer()));
                |        }
                |    }
            """.trimMargin()

            m == "glBindSamplers" && params == listOf("int", "int", "java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindSamplers(p0, p1, p2);
                |        if (p2 == null) {
                |            BridgeSupport.enqueue(() -> $real(p0, p1, (java.nio.IntBuffer) null));
                |        } else {
                |            BridgeSupport.enqueueSnapshot(p2, snapshot -> $real(p0, p1, snapshot.asIntBuffer()));
                |        }
                |    }
            """.trimMargin()

            m == "glBindTextureUnit" && params == listOf("int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindTextureUnit(p0, p1);
                |        if (p1 > 0) {
                |            BridgeSupport.onSharedTextureCreated(p1);
                |        }
                |        BridgeSupport.invalidateStateTex2d();
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1);
                |            BridgeSupport.onExecutedBindTextureUnit(p0, p1);
                |        });
                |    }
            """.trimMargin()

            m == "glCreateTextures" && params == listOf("int") -> """
                |    $sig {
                |        final int texture = BridgeSupport.blockingGetResource(() -> {
                |            final int created = $real(p0);
                |            BridgeSupport.onExecutedCreateTexture(p0, created);
                |            return created;
                |        });
                |        BridgeSupport.simulatedState().onCreateTexture(p0, texture);
                |        BridgeSupport.onSharedTextureCreated(texture);
                |        BridgeSupport.onSharedTextureTarget(p0, texture);
                |        return texture;
                |    }
            """.trimMargin()

            m == "glCreateTextures" && params == listOf("int", "java.nio.IntBuffer") -> """
                |    $sig {
                |        final int base = p1.position();
                |        final int count = p1.remaining();
                |        BridgeSupport.blockingWaitResource(() -> {
                |            $real(p0, p1);
                |            for (int i = base; i < base + count; i++) {
                |                BridgeSupport.onExecutedCreateTexture(p0, p1.get(i));
                |            }
                |        });
                |        final github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState state = BridgeSupport.simulatedState();
                |        for (int i = base; i < base + count; i++) {
                |            final int tex = p1.get(i);
                |            state.onCreateTexture(p0, tex);
                |            BridgeSupport.onSharedTextureCreated(tex);
                |            BridgeSupport.onSharedTextureTarget(p0, tex);
                |        }
                |    }
            """.trimMargin()

            m == "glCreateTextures" && params == listOf("int", "int[]") -> """
                |    $sig {
                |        if (p1 == null || p1.length == 0) {
                |            return;
                |        }
                |        BridgeSupport.blockingWaitResource(() -> {
                |            $real(p0, p1);
                |            for (int tex : p1) {
                |                BridgeSupport.onExecutedCreateTexture(p0, tex);
                |            }
                |        });
                |        final github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState state = BridgeSupport.simulatedState();
                |        for (int tex : p1) {
                |            state.onCreateTexture(p0, tex);
                |            BridgeSupport.onSharedTextureCreated(tex);
                |            BridgeSupport.onSharedTextureTarget(p0, tex);
                |        }
                |    }
            """.trimMargin()

            m == "glBindTextures" && params == listOf("int", "int", "java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindTextures(p0, p1, p2);
                |        if (p2 != null) {
                |            for (int i = p2.position(), lim = Math.min(p2.limit(), p2.position() + Math.max(0, p1)); i < lim; i++) {
                |                final int tex = p2.get(i);
                |                if (tex > 0) {
                |                    BridgeSupport.onSharedTextureCreated(tex);
                |                }
                |            }
                |        }
                |        BridgeSupport.invalidateStateTex2d();
                |        if (p2 == null) {
                |            BridgeSupport.enqueue(() -> {
                |                $real(p0, p1, null);
                |                BridgeSupport.onExecutedBindTextures(p0, p1, null);
                |            });
                |            return;
                |        }
                |        BridgeSupport.enqueueSnapshot(p2, snapshot -> {
                |            final java.nio.IntBuffer view = snapshot.asIntBuffer();
                |            $real(p0, p1, view);
                |            BridgeSupport.onExecutedBindTextures(p0, p1, view);
                |        });
                |    }
            """.trimMargin()

            m == "glBindTextures" && params == listOf("int", "java.nio.IntBuffer") -> """
                |    $sig {
                |        if (p1 == null) {
                |            BridgeSupport.enqueue(() -> $real(p0, (java.nio.IntBuffer) null));
                |            return;
                |        }
                |        final int count = p1.remaining();
                |        BridgeSupport.simulatedState().onBindTextures(p0, count, p1);
                |        for (int i = p1.position(), lim = p1.limit(); i < lim; i++) {
                |            final int tex = p1.get(i);
                |            if (tex > 0) {
                |                BridgeSupport.onSharedTextureCreated(tex);
                |            }
                |        }
                |        BridgeSupport.invalidateStateTex2d();
                |        BridgeSupport.enqueueSnapshot(p1, snapshot -> {
                |            final java.nio.IntBuffer view = snapshot.asIntBuffer();
                |            $real(p0, view);
                |            BridgeSupport.onExecutedBindTextures(p0, count, view);
                |        });
                |    }
            """.trimMargin()

            m == "glBindTextures" && params == listOf("int", "int[]") -> """
                |    $sig {
                |        if (p1 == null) {
                |            BridgeSupport.enqueue(() -> $real(p0, (int[]) null));
                |            return;
                |        }
                |        final int[] copy = p1.clone();
                |        BridgeSupport.simulatedState().onBindTextures(p0, copy);
                |        for (int tex : copy) {
                |            if (tex > 0) {
                |                BridgeSupport.onSharedTextureCreated(tex);
                |            }
                |        }
                |        BridgeSupport.invalidateStateTex2d();
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, copy);
                |            BridgeSupport.onExecutedBindTextures(p0, copy.length, java.nio.IntBuffer.wrap(copy));
                |        });
                |    }
            """.trimMargin()

            m == "glActiveTextureARB" && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.enqueueActiveTexture(p0, () -> {
                |            $real(p0);
                |            BridgeSupport.onExecutedActiveTexture(p0);
                |        });
                |    }
            """.trimMargin()

            m == "glClientActiveTextureARB" && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0);
                |            BridgeSupport.onExecutedClientActiveTexture(p0);
                |        });
                |    }
            """.trimMargin()

            m == "glBindProgramPipeline" && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindProgramPipeline(p0);
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0);
                |            BridgeSupport.onExecutedBindProgramPipeline(p0);
                |        });
                |    }
            """.trimMargin()

            m == "glDeleteProgramPipelines" && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDeleteProgramPipeline(p0);
                |        BridgeSupport.enqueue(() -> $real(p0));
                |    }
            """.trimMargin()

            m == "glDeleteProgramPipelines" && params == listOf("java.nio.IntBuffer") -> """
                |    $sig {
                |        for (int i = p0.position(), lim = p0.limit(); i < lim; i++) {
                |            BridgeSupport.simulatedState().onDeleteProgramPipeline(p0.get(i));
                |        }
                |        BridgeSupport.enqueueSnapshot(p0, snapshot -> $real(snapshot.asIntBuffer()));
                |    }
            """.trimMargin()

            m == "glUseProgramObjectARB" && params == listOf("int") -> """
                |    $sig {
                |        if (p0 > 0) {
                |            BridgeSupport.onSharedProgramCreated(p0);
                |        }
                |        BridgeSupport.simulatedState().onUseProgram(p0, BridgeSupport::onSharedProgramDeleted);
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0);
                |            BridgeSupport.onExecutedUseProgram(p0);
                |        });
                |    }
            """.trimMargin()

            (m == "glBlendEquationSeparate" || m == "glBlendEquationSeparateEXT") && params == listOf("int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBlendEquationSeparate(p0, p1);
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1);
                |            BridgeSupport.onExecutedBlendEquationSeparate(p0, p1);
                |        });
                |    }
            """.trimMargin()

            (m == "glBlendEquationEXT" || m == "glBlendEquation") && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBlendEquation(p0);
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0);
                |            BridgeSupport.onExecutedBlendEquation(p0);
                |        });
                |    }
            """.trimMargin()

            m == "glBindMultiTextureEXT" && params == listOf("int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindMultiTexture(p0, p1, p2);
                |        if (p2 > 0) {
                |            BridgeSupport.onSharedTextureCreated(p2);
                |            BridgeSupport.onSharedTextureTarget(p1, p2);
                |        }
                |        BridgeSupport.invalidateStateTex2d();
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1, p2);
                |            if (p1 == org.lwjgl.opengl.GL11.GL_TEXTURE_2D) {
                |                BridgeSupport.onExecutedBindTextureUnit(p0 - org.lwjgl.opengl.GL13.GL_TEXTURE0, p2);
                |            }
                |        });
                |    }
            """.trimMargin()

            m == "glBlendFuncSeparateEXT" && params == listOf("int", "int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBlendFuncSeparate(p0, p1, p2, p3);
                |        BridgeSupport.invalidateStateBlend();
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1, p2, p3);
                |            BridgeSupport.onExecutedBlendFuncSeparate(p0, p1, p2, p3);
                |        });
                |    }
            """.trimMargin()

            m in setOf("glBlendFunci", "glBlendFunciARB", "glBlendFuncIndexedAMD") &&
                params == listOf("int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBlendFunci(p0, p1, p2);
                |        BridgeSupport.invalidateStateBlend();
                |        BridgeSupport.enqueue(() -> {
                |            $real($args);
                |            BridgeSupport.onExecutedBlendFuncUnknown();
                |        });
                |    }
            """.trimMargin()

            m in setOf("glBlendFuncSeparatei", "glBlendFuncSeparateiARB", "glBlendFuncSeparateIndexedAMD") &&
                params == listOf("int", "int", "int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBlendFuncSeparatei(p0, p1, p2, p3, p4);
                |        BridgeSupport.invalidateStateBlend();
                |        BridgeSupport.enqueue(() -> {
                |            $real($args);
                |            BridgeSupport.onExecutedBlendFuncUnknown();
                |        });
                |    }
            """.trimMargin()

            m in setOf("glBlendEquationi", "glBlendEquationiARB", "glBlendEquationIndexedAMD") &&
                params == listOf("int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBlendEquationi(p0, p1);
                |        BridgeSupport.enqueue(() -> {
                |            $real($args);
                |            BridgeSupport.onExecutedBlendEquationUnknown();
                |        });
                |    }
            """.trimMargin()

            m in setOf("glBlendEquationSeparatei", "glBlendEquationSeparateiARB", "glBlendEquationSeparateIndexedAMD") &&
                params == listOf("int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBlendEquationSeparatei(p0, p1, p2);
                |        BridgeSupport.enqueue(() -> {
                |            $real($args);
                |            BridgeSupport.onExecutedBlendEquationUnknown();
                |        });
                |    }
            """.trimMargin()

            (m == "glColorMaski" || m == "glColorMaskIndexedEXT") &&
                params == listOf("int", "boolean", "boolean", "boolean", "boolean") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onColorMaski(p0, p1, p2, p3, p4);
                |        BridgeSupport.invalidateStateColorMask();
                |        BridgeSupport.enqueue(() -> {
                |            $real($args);
                |            BridgeSupport.onExecutedColorMaskUnknown();
                |        });
                |    }
            """.trimMargin()

            (m == "glEnablei" || m == "glEnableIndexedEXT") && params == listOf("int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onEnablei(p0, p1);
                |        BridgeSupport.invalidateStateCap(p0);
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1);
                |            BridgeSupport.onExecutedCapUnknown(p0);
                |        });
                |    }
            """.trimMargin()

            (m == "glDisablei" || m == "glDisableIndexedEXT") && params == listOf("int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDisablei(p0, p1);
                |        BridgeSupport.invalidateStateCap(p0);
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1);
                |            BridgeSupport.onExecutedCapUnknown(p0);
                |        });
                |    }
            """.trimMargin()

            m == "glViewportIndexedf" && params == listOf("int", "float", "float", "float", "float") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onViewportIndexed(p0, p1, p2, p3, p4);
                |        BridgeSupport.enqueue(() -> $real($args));
                |    }
            """.trimMargin()

            m == "glViewportIndexed" && params == listOf("int", "java.nio.FloatBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onViewportIndexed(p0, p1);
                |        if (p1 == null) {
                |            BridgeSupport.enqueue(() -> $real(p0, (java.nio.FloatBuffer) null));
                |        } else {
                |            BridgeSupport.enqueueSnapshot(p1, snapshot -> $real(p0, snapshot.asFloatBuffer()));
                |        }
                |    }
            """.trimMargin()

            m == "glViewportArray" && params == listOf("int", "java.nio.FloatBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onViewportArray(p0, p1);
                |        if (p1 == null) {
                |            BridgeSupport.enqueue(() -> $real(p0, (java.nio.FloatBuffer) null));
                |        } else {
                |            BridgeSupport.enqueueSnapshot(p1, snapshot -> $real(p0, snapshot.asFloatBuffer()));
                |        }
                |    }
            """.trimMargin()

            m == "glScissorIndexed" && params == listOf("int", "int", "int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onScissorIndexed(p0, p1, p2, p3, p4);
                |        BridgeSupport.enqueue(() -> $real($args));
                |    }
            """.trimMargin()

            m == "glScissorIndexed" && params == listOf("int", "java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onScissorIndexed(p0, p1);
                |        if (p1 == null) {
                |            BridgeSupport.enqueue(() -> $real(p0, (java.nio.IntBuffer) null));
                |        } else {
                |            BridgeSupport.enqueueSnapshot(p1, snapshot -> $real(p0, snapshot.asIntBuffer()));
                |        }
                |    }
            """.trimMargin()

            m == "glScissorArray" && params == listOf("int", "java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onScissorArray(p0, p1);
                |        if (p1 == null) {
                |            BridgeSupport.enqueue(() -> $real(p0, (java.nio.IntBuffer) null));
                |        } else {
                |            BridgeSupport.enqueueSnapshot(p1, snapshot -> $real(p0, snapshot.asIntBuffer()));
                |        }
                |    }
            """.trimMargin()

            m == "glDepthRangef" && params == listOf("float", "float") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDepthRange(p0, p1);
                |        BridgeSupport.enqueue(() -> $real(p0, p1));
                |    }
            """.trimMargin()

            m == "glDepthRangeIndexed" && params == listOf("int", "double", "double") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDepthRangeIndexed(p0, p1, p2);
                |        BridgeSupport.enqueue(() -> $real(p0, p1, p2));
                |    }
            """.trimMargin()

            m == "glDepthRangeArray" && params == listOf("int", "java.nio.DoubleBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDepthRangeArray(p0, p1);
                |        if (p1 == null) {
                |            BridgeSupport.enqueue(() -> $real(p0, (java.nio.DoubleBuffer) null));
                |        } else {
                |            BridgeSupport.enqueueSnapshot(p1, snapshot -> $real(p0, snapshot.asDoubleBuffer()));
                |        }
                |    }
            """.trimMargin()

            m == "glGetInteger64" && params == listOf("int") && method.ret == "long" -> """
                |    $sig {
                |        return GlStateQueries.getInteger64(p0, () -> $real(p0));
                |    }
            """.trimMargin()

            m == "glGetInteger64" && params == listOf("int", "java.nio.LongBuffer") && method.ret == "void" -> """
                |    $sig {
                |        GlStateQueries.getInteger64(p0, p1, buf -> $real(p0, buf));
                |    }
            """.trimMargin()

            m == "glGetInteger64" && params == listOf("int", "int") && method.ret == "long" -> """
                |    $sig {
                |        return GlStateQueries.getInteger64Indexed(p0, p1, () -> $real(p0, p1));
                |    }
            """.trimMargin()

            m == "glGetInteger64" && params == listOf("int", "int", "java.nio.LongBuffer") && method.ret == "void" -> """
                |    $sig {
                |        GlStateQueries.getInteger64Indexed(p0, p1, p2, buf -> $real(p0, p1, buf));
                |    }
            """.trimMargin()

            (m == "glGetInteger" || m == "glGetIntegerIndexedEXT") && params == listOf("int", "int") && method.ret == "int" -> """
                |    $sig {
                |        return GlStateQueries.getIntegerIndexed(p0, p1, () -> $real(p0, p1));
                |    }
            """.trimMargin()

            (m == "glGetInteger" || m == "glGetIntegerIndexedEXT") &&
                params == listOf("int", "int", "java.nio.IntBuffer") && method.ret == "void" -> """
                |    $sig {
                |        GlStateQueries.getIntegerIndexed(p0, p1, p2, buf -> $real(p0, p1, buf));
                |    }
            """.trimMargin()

            (m == "glGetBoolean" || m == "glGetBooleanIndexedEXT") && params == listOf("int", "int") && method.ret == "boolean" -> """
                |    $sig {
                |        return GlStateQueries.getBooleanIndexed(p0, p1, () -> $real(p0, p1));
                |    }
            """.trimMargin()

            (m == "glGetBoolean" || m == "glGetBooleanIndexedEXT") &&
                params == listOf("int", "int", "java.nio.ByteBuffer") && method.ret == "void" -> """
                |    $sig {
                |        GlStateQueries.getBooleanIndexed(p0, p1, p2, buf -> $real(p0, p1, buf));
                |    }
            """.trimMargin()

            (m == "glIsEnabledi" || m == "glIsEnabledIndexedEXT") && params == listOf("int", "int") && method.ret == "boolean" -> """
                |    $sig {
                |        return GlStateQueries.isEnabledIndexed(p0, p1, () -> $real(p0, p1));
                |    }
            """.trimMargin()

            (m == "glGetFloat" || m == "glGetFloatIndexedEXT") && params == listOf("int", "int") && method.ret == "float" -> """
                |    $sig {
                |        return GlStateQueries.getFloatIndexed(p0, p1, () -> $real(p0, p1));
                |    }
            """.trimMargin()

            (m == "glGetFloat" || m == "glGetFloatIndexedEXT") &&
                params == listOf("int", "int", "java.nio.FloatBuffer") && method.ret == "void" -> """
                |    $sig {
                |        GlStateQueries.getFloatIndexed(p0, p1, p2, buf -> $real(p0, p1, buf));
                |    }
            """.trimMargin()

            (m == "glGetDouble" || m == "glGetDoubleIndexedEXT") && params == listOf("int", "int") && method.ret == "double" -> """
                |    $sig {
                |        return GlStateQueries.getDoubleIndexed(p0, p1, () -> $real(p0, p1));
                |    }
            """.trimMargin()

            (m == "glGetDouble" || m == "glGetDoubleIndexedEXT") &&
                params == listOf("int", "int", "java.nio.DoubleBuffer") && method.ret == "void" -> """
                |    $sig {
                |        GlStateQueries.getDoubleIndexed(p0, p1, p2, buf -> $real(p0, p1, buf));
                |    }
            """.trimMargin()

            m == "glGetStringi" && params == listOf("int", "int") && method.ret == "java.lang.String" -> """
                |    $sig {
                |        return GlStateQueries.getStringIndexed(p0, p1, () -> $real(p0, p1));
                |    }
            """.trimMargin()

            (m == "glGetAttribLocation" || m == "glGetAttribLocationARB") &&
                params == listOf("int", "java.lang.CharSequence") && method.ret == "int" -> """
                |    $sig {
                |        final String nameStr = p1.toString();
                |        return UniformLookup.lookupNamed(p0, UniformLookup.NS_ATTRIB + nameStr,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, nameStr)));
                |    }
            """.trimMargin()

            (m == "glGetAttribLocation" || m == "glGetAttribLocationARB") &&
                params == listOf("int", "java.nio.ByteBuffer") && method.ret == "int" -> """
                |    $sig {
                |        return UniformLookup.lookupNamedByteBuffer(p0, UniformLookup.NS_ATTRIB, p1,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1)));
                |    }
            """.trimMargin()

            m == "glGetUniformBlockIndex" && params == listOf("int", "java.lang.CharSequence") && method.ret == "int" -> """
                |    $sig {
                |        final String nameStr = p1.toString();
                |        return UniformLookup.lookupNamed(p0, UniformLookup.NS_UNIFORM_BLOCK + nameStr,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, nameStr)));
                |    }
            """.trimMargin()

            m == "glGetUniformBlockIndex" && params == listOf("int", "java.nio.ByteBuffer") && method.ret == "int" -> """
                |    $sig {
                |        return UniformLookup.lookupNamedByteBuffer(p0, UniformLookup.NS_UNIFORM_BLOCK, p1,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1)));
                |    }
            """.trimMargin()

            m == "glGetFragDataLocation" && params == listOf("int", "java.lang.CharSequence") && method.ret == "int" -> """
                |    $sig {
                |        final String nameStr = p1.toString();
                |        return UniformLookup.lookupNamed(p0, UniformLookup.NS_FRAG_DATA_LOCATION + nameStr,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, nameStr)));
                |    }
            """.trimMargin()

            m == "glGetFragDataLocation" && params == listOf("int", "java.nio.ByteBuffer") && method.ret == "int" -> """
                |    $sig {
                |        return UniformLookup.lookupNamedByteBuffer(p0, UniformLookup.NS_FRAG_DATA_LOCATION, p1,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1)));
                |    }
            """.trimMargin()

            m == "glGetFragDataIndex" && params == listOf("int", "java.lang.CharSequence") && method.ret == "int" -> """
                |    $sig {
                |        final String nameStr = p1.toString();
                |        return UniformLookup.lookupNamed(p0, UniformLookup.NS_FRAG_DATA_INDEX + nameStr,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, nameStr)));
                |    }
            """.trimMargin()

            m == "glGetFragDataIndex" && params == listOf("int", "java.nio.ByteBuffer") && method.ret == "int" -> """
                |    $sig {
                |        return UniformLookup.lookupNamedByteBuffer(p0, UniformLookup.NS_FRAG_DATA_INDEX, p1,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1)));
                |    }
            """.trimMargin()

            m == "glGetSubroutineIndex" && params == listOf("int", "int", "java.lang.CharSequence") && method.ret == "int" -> """
                |    $sig {
                |        final String nameStr = p2.toString();
                |        return UniformLookup.lookupNamed(p0, UniformLookup.NS_SUBROUTINE_INDEX + p1 + ":" + nameStr,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1, nameStr)));
                |    }
            """.trimMargin()

            m == "glGetSubroutineIndex" && params == listOf("int", "int", "java.nio.ByteBuffer") && method.ret == "int" -> """
                |    $sig {
                |        return UniformLookup.lookupNamedByteBuffer(p0, UniformLookup.NS_SUBROUTINE_INDEX + p1 + ":", p2,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1, p2)));
                |    }
            """.trimMargin()

            m == "glGetSubroutineUniformLocation" && params == listOf("int", "int", "java.lang.CharSequence") && method.ret == "int" -> """
                |    $sig {
                |        final String nameStr = p2.toString();
                |        return UniformLookup.lookupNamed(p0, UniformLookup.NS_SUBROUTINE_UNIFORM + p1 + ":" + nameStr,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1, nameStr)));
                |    }
            """.trimMargin()

            m == "glGetSubroutineUniformLocation" && params == listOf("int", "int", "java.nio.ByteBuffer") && method.ret == "int" -> """
                |    $sig {
                |        return UniformLookup.lookupNamedByteBuffer(p0, UniformLookup.NS_SUBROUTINE_UNIFORM + p1 + ":", p2,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1, p2)));
                |    }
            """.trimMargin()

            m == "glGetProgramResourceIndex" && params == listOf("int", "int", "java.lang.CharSequence") && method.ret == "int" -> """
                |    $sig {
                |        final String nameStr = p2.toString();
                |        return UniformLookup.lookupNamed(p0, UniformLookup.NS_PROGRAM_RESOURCE_INDEX + p1 + ":" + nameStr,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1, nameStr)));
                |    }
            """.trimMargin()

            m == "glGetProgramResourceIndex" && params == listOf("int", "int", "java.nio.ByteBuffer") && method.ret == "int" -> """
                |    $sig {
                |        return UniformLookup.lookupNamedByteBuffer(p0, UniformLookup.NS_PROGRAM_RESOURCE_INDEX + p1 + ":", p2,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1, p2)));
                |    }
            """.trimMargin()

            m == "glGetProgramResourceLocation" && params == listOf("int", "int", "java.lang.CharSequence") && method.ret == "int" -> """
                |    $sig {
                |        final String nameStr = p2.toString();
                |        return UniformLookup.lookupNamed(p0, UniformLookup.NS_PROGRAM_RESOURCE_LOCATION + p1 + ":" + nameStr,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1, nameStr)));
                |    }
            """.trimMargin()

            m == "glGetProgramResourceLocation" && params == listOf("int", "int", "java.nio.ByteBuffer") && method.ret == "int" -> """
                |    $sig {
                |        return UniformLookup.lookupNamedByteBuffer(p0, UniformLookup.NS_PROGRAM_RESOURCE_LOCATION + p1 + ":", p2,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1, p2)));
                |    }
            """.trimMargin()

            m == "glGetProgramResourceLocationIndex" && params == listOf("int", "int", "java.lang.CharSequence") && method.ret == "int" -> """
                |    $sig {
                |        final String nameStr = p2.toString();
                |        return UniformLookup.lookupNamed(p0, UniformLookup.NS_PROGRAM_RESOURCE_LOCATION_INDEX + p1 + ":" + nameStr,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1, nameStr)));
                |    }
            """.trimMargin()

            m == "glGetProgramResourceLocationIndex" && params == listOf("int", "int", "java.nio.ByteBuffer") && method.ret == "int" -> """
                |    $sig {
                |        return UniformLookup.lookupNamedByteBuffer(p0, UniformLookup.NS_PROGRAM_RESOURCE_LOCATION_INDEX + p1 + ":", p2,
                |                () -> BridgeSupport.blockingGetResource(() -> $real(p0, p1, p2)));
                |    }
            """.trimMargin()

            m == "glTexStorage2D" && params == listOf("int", "int", "int", "int", "int") && method.ret == "void" -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onTexStorage2D(p0, p2, p3, p4);
                |        BridgeSupport.enqueue(() -> $real($args));
                |    }
            """.trimMargin()

            m == "glStencilFuncSeparate" && params == listOf("int", "int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onStencilFuncSeparate(p0, p1, p2, p3);
                |        BridgeSupport.invalidateStateStencilFunc();
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1, p2, p3);
                |            BridgeSupport.onExecutedStencilFuncSeparate(p0, p1, p2, p3);
                |        });
                |    }
            """.trimMargin()

            m == "glStencilFuncSeparateATI" && params == listOf("int", "int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onStencilFuncSeparate(p0, p1, p2, p3);
                |        BridgeSupport.invalidateStateStencilFunc();
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1, p2, p3);
                |            BridgeSupport.onExecutedStencilParamsUnknown();
                |        });
                |    }
            """.trimMargin()

            m == "glStencilOpSeparate" && params == listOf("int", "int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onStencilOpSeparate(p0, p1, p2, p3);
                |        BridgeSupport.invalidateStateStencilOp();
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1, p2, p3);
                |            BridgeSupport.onExecutedStencilOpSeparate(p0, p1, p2, p3);
                |        });
                |    }
            """.trimMargin()

            m == "glStencilOpSeparateATI" && params == listOf("int", "int", "int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onStencilOpSeparate(p0, p1, p2, p3);
                |        BridgeSupport.invalidateStateStencilOp();
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1, p2, p3);
                |            BridgeSupport.onExecutedStencilParamsUnknown();
                |        });
                |    }
            """.trimMargin()

            m == "glStencilMaskSeparate" && params == listOf("int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onStencilMaskSeparate(p0, p1);
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0, p1);
                |            BridgeSupport.onExecutedStencilMaskSeparate(p0, p1);
                |        });
                |    }
            """.trimMargin()

            m == "glActiveStencilFaceEXT" && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.invalidateStateStencilFunc();
                |        BridgeSupport.invalidateStateStencilOp();
                |        BridgeSupport.enqueue(() -> {
                |            $real(p0);
                |            BridgeSupport.onExecutedStencilParamsUnknown();
                |        });
                |    }
            """.trimMargin()

            (m == "glBlendColor" || m == "glBlendColorEXT") && params == listOf("float", "float", "float", "float") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBlendColor(p0, p1, p2, p3);
                |        BridgeSupport.enqueue(() -> $real(p0, p1, p2, p3));
                |    }
            """.trimMargin()

            m == "glLogicOp" && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onLogicOp(p0);
                |        BridgeSupport.enqueue(() -> $real(p0));
                |    }
            """.trimMargin()

            m == "glPolygonOffset" && params == listOf("float", "float") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onPolygonOffset(p0, p1);
                |        BridgeSupport.enqueue(() -> $real(p0, p1));
                |    }
            """.trimMargin()

            (m == "glBindRenderbuffer" || m == "glBindRenderbufferEXT") && params == listOf("int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindRenderbuffer(p0, p1);
                |        BridgeSupport.enqueue(() -> $real(p0, p1));
                |    }
            """.trimMargin()

            (m == "glDeleteRenderbuffers" || m == "glDeleteRenderbuffersEXT") && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDeleteRenderbuffer(p0);
                |        BridgeSupport.enqueue(() -> $real(p0));
                |    }
            """.trimMargin()

            (m == "glDeleteRenderbuffers" || m == "glDeleteRenderbuffersEXT") && params == listOf("java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDeleteRenderbuffers(p0);
                |        BridgeSupport.enqueueSnapshot(p0, snapshot -> $real(snapshot.asIntBuffer()));
                |    }
            """.trimMargin()

            m == "glBindSampler" && params == listOf("int", "int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onBindSampler(p0, p1);
                |        BridgeSupport.enqueue(() -> $real(p0, p1));
                |    }
            """.trimMargin()

            m == "glDeleteSamplers" && params == listOf("int") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDeleteSampler(p0);
                |        BridgeSupport.enqueue(() -> $real(p0));
                |    }
            """.trimMargin()

            m == "glDeleteSamplers" && params == listOf("java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onDeleteSamplers(p0);
                |        BridgeSupport.enqueueSnapshot(p0, snapshot -> $real(snapshot.asIntBuffer()));
                |    }
            """.trimMargin()

            m in setOf(
                "glFramebufferTexture", "glFramebufferTextureARB", "glFramebufferTexture1D", "glFramebufferTexture2D",
                "glFramebufferTexture3D", "glFramebufferTextureLayer", "glFramebufferRenderbuffer",
                "glFramebufferParameteri",
                "glFramebufferTexture1DEXT", "glFramebufferTexture2DEXT", "glFramebufferTexture3DEXT",
                "glFramebufferTextureLayerEXT", "glFramebufferRenderbufferEXT"
            ) && params.isNotEmpty() && params[0] == "int" && method.ret == "void" -> """
                |    $sig {
                |        BridgeSupport.simulatedState().onFramebufferAttachmentChanged(p0);
                |        BridgeSupport.enqueue(() -> $real($args));
                |    }
            """.trimMargin()

            m in setOf(
                "glNamedFramebufferTexture", "glNamedFramebufferTextureLayer",
                "glNamedFramebufferRenderbuffer", "glNamedFramebufferParameteri",
                "glRenderbufferStorage", "glRenderbufferStorageEXT",
                "glRenderbufferStorageMultisample", "glRenderbufferStorageMultisampleEXT",
                "glNamedRenderbufferStorage", "glNamedRenderbufferStorageMultisample",
                "glTexImage2DMultisample", "glTexStorage2DMultisample"
            ) && method.ret == "void" -> """
                |    $sig {
                |        BridgeSupport.simulatedState().invalidateFramebufferConstantsAll();
                |        BridgeSupport.enqueue(() -> $real($args));
                |    }
            """.trimMargin()

            m == "glGenVertexArrays" && params.isEmpty() && method.ret == "int" -> """
                |    $sig {
                |        return BridgeSupport.acquireVertexArrayId();
                |    }
            """.trimMargin()

            m == "glGenVertexArrays" && params == listOf("java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.acquireVertexArrayIds(p0);
                |    }
            """.trimMargin()

            (m == "glGenFramebuffers" || m == "glGenFramebuffersEXT") && params.isEmpty() && method.ret == "int" -> """
                |    $sig {
                |        return BridgeSupport.acquireFramebufferId();
                |    }
            """.trimMargin()

            (m == "glGenFramebuffers" || m == "glGenFramebuffersEXT") && params == listOf("java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.acquireFramebufferIds(p0);
                |    }
            """.trimMargin()

            (m == "glGenRenderbuffers" || m == "glGenRenderbuffersEXT") && params.isEmpty() && method.ret == "int" -> """
                |    $sig {
                |        return BridgeSupport.acquireRenderbufferId();
                |    }
            """.trimMargin()

            (m == "glGenRenderbuffers" || m == "glGenRenderbuffersEXT") && params == listOf("java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.acquireRenderbufferIds(p0);
                |    }
            """.trimMargin()

            m == "glGenSamplers" && params.isEmpty() && method.ret == "int" -> """
                |    $sig {
                |        return BridgeSupport.acquireSamplerId();
                |    }
            """.trimMargin()

            m == "glGenSamplers" && params == listOf("java.nio.IntBuffer") -> """
                |    $sig {
                |        BridgeSupport.acquireSamplerIds(p0);
                |    }
            """.trimMargin()

            (m == "glLoadTransposeMatrixARB" || m == "glMultTransposeMatrixARB") && params == listOf("java.nio.FloatBuffer") -> """
                |    $sig {
                |        BridgeSupport.enqueueSnapshot(p0, snapshot -> {
                |            $real(snapshot.asFloatBuffer());
                |            BridgeSupport.onExecutedMatrixModified();
                |        });
                |    }
            """.trimMargin()

            owner == "GL15" && m == "glGetBufferPointer" && params == listOf("int", "int") -> """
                |    $sig {
                |        return BridgeSupport.blockingGet(() -> {
                |            long address = org.lwjgl.opengl.GL15C.glGetBufferPointer(p0, p1);
                |            if (address == 0L) {
                |                return null;
                |            }
                |            int size = org.lwjgl.opengl.GL15C.glGetBufferParameteri(p0, org.lwjgl.opengl.GL15C.GL_BUFFER_SIZE);
                |            return org.lwjgl.system.MemoryUtil.memByteBuffer(address, Math.max(0, size));
                |        });
                |    }
            """.trimMargin()

            owner == "GL45" && m == "glGetNamedBufferPointer" && params == listOf("int", "int") -> """
                |    $sig {
                |        return BridgeSupport.blockingGet(() -> {
                |            long address = org.lwjgl.opengl.GL45C.glGetNamedBufferPointer(p0, p1);
                |            if (address == 0L) {
                |                return null;
                |            }
                |            int size = org.lwjgl.opengl.GL45C.glGetNamedBufferParameteri(p0, org.lwjgl.opengl.GL15C.GL_BUFFER_SIZE);
                |            return org.lwjgl.system.MemoryUtil.memByteBuffer(address, Math.max(0, size));
                |        });
                |    }
            """.trimMargin()

            owner == "ARBDirectStateAccess" && m == "glGetNamedBufferPointer" && params == listOf("int", "int") -> """
                |    $sig {
                |        return BridgeSupport.blockingGet(() -> {
                |            long address;
                |            try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
                |                org.lwjgl.PointerBuffer ptr = stack.mallocPointer(1);
                |                org.lwjgl.opengl.ARBDirectStateAccess.glGetNamedBufferPointerv(p0, p1, ptr);
                |                address = ptr.get(0);
                |            }
                |            if (address == 0L) {
                |                return null;
                |            }
                |            int size = org.lwjgl.opengl.ARBDirectStateAccess.glGetNamedBufferParameteri(
                |                    p0, org.lwjgl.opengl.GL15C.GL_BUFFER_SIZE);
                |            return org.lwjgl.system.MemoryUtil.memByteBuffer(address, Math.max(0, size));
                |        });
                |    }
            """.trimMargin()

            else -> null
        }
    }

    private fun renderClass(name: String, methods: List<Pair<MethodInfo, String>>, handwritten: Boolean): String {
        val methodBlocks = methods.map { (method, category) -> renderMethod(name, method, category) }
        val bodyText = methodBlocks.joinToString("\n")
        val imports = listOf("BridgeSupport", "GetBufferFill", "GlStateQueries", "UniformLookup")
            .filter { "$it." in bodyText }
            .map { "import github.kasuminova.flare2d.bridge.opengl.state.$it;" }

        val sb = StringBuilder()
        sb.append("// GENERATED by GenerateGlBridgeTask; do not edit manually.\n")
        sb.append("package github.kasuminova.flare2d.bridge.opengl.mirror;\n\n")
        if (imports.isNotEmpty()) {
            for (imp in imports) {
                sb.append(imp).append('\n')
            }
            sb.append('\n')
        }
        if (handwritten) {
            sb.append("public class ${name}Gen {\n")
            sb.append("    protected ${name}Gen() {\n")
            sb.append("    }\n")
        } else {
            sb.append("public final class $name {\n")
            sb.append("    private $name() {\n")
            sb.append("    }\n")
        }
        for (block in methodBlocks) {
            sb.append('\n').append(block).append('\n')
        }
        sb.append("}\n")
        return sb.toString()
    }

    private fun formatJavaType(type: Type): String = when (type.sort) {
        Type.VOID -> "void"
        Type.BOOLEAN -> "boolean"
        Type.CHAR -> "char"
        Type.BYTE -> "byte"
        Type.SHORT -> "short"
        Type.INT -> "int"
        Type.FLOAT -> "float"
        Type.LONG -> "long"
        Type.DOUBLE -> "double"
        Type.ARRAY -> formatJavaType(type.elementType) + "[]".repeat(type.dimensions)
        Type.OBJECT -> type.className
        else -> throw GradleException("不支持的 JVM 类型：$type")
    }

    private fun compareStringLists(a: List<String>, b: List<String>): Int {
        val min = minOf(a.size, b.size)
        for (i in 0 until min) {
            val cmp = a[i].compareTo(b[i])
            if (cmp != 0) return cmp
        }
        return a.size.compareTo(b.size)
    }

    companion object {

        private const val LWJGL_PREFIX = "org/lwjgl/opengl/"
        private const val BRIDGE_PACKAGE_PATH = "github/kasuminova/flare2d/bridge/opengl/mirror"
        private const val GLSYNC_TYPE = "org.lwjgl.opengl.GLSync"
        private val RESOURCE_GET_RE = Regex("^gl(Gen|Create|New)")

        private val EXCLUDED = setOf(
            "Display", "GLContext", "Util", "AWTUtil", "ContextGL", "ContextGLES",
            "LinuxEvent", "LinuxKeycodes", "MacOSXNativeMouse", "NVPresentVideoUtil",
            "NVVideoCaptureUtil", "Pbuffer", "Sync", "WindowsDisplay", "WindowsKeycodes",
            "XRandR"
        )

        private val INFRA_HANDWRITTEN = listOf(
            "Display",
            "GLContext",
            "Drawable",
            "SharedDrawable",
            "GLSync",
            "Util"
        )

        private val BUFFER_TYPES = setOf(
            "java.nio.IntBuffer",
            "java.nio.ByteBuffer",
            "java.nio.FloatBuffer",
            "java.nio.DoubleBuffer",
            "java.nio.ShortBuffer",
            "java.nio.LongBuffer"
        )

        private val FILL_METHOD = mapOf(
            "java.nio.IntBuffer" to "fillInts",
            "java.nio.FloatBuffer" to "fillFloats",
            "java.nio.ByteBuffer" to "fillBooleans",
            "java.nio.DoubleBuffer" to "fillDoubles",
            "java.nio.LongBuffer" to "fillLongs"
        )

        private val SNAPSHOT_VIEW = mapOf(
            "java.nio.IntBuffer" to "asIntBuffer()",
            "java.nio.FloatBuffer" to "asFloatBuffer()",
            "java.nio.DoubleBuffer" to "asDoubleBuffer()",
            "java.nio.ShortBuffer" to "asShortBuffer()"
        )

        private val CALLBACK_TYPES = setOf(
            "org.lwjgl.opengl.KHRDebugCallback",
            "org.lwjgl.opengl.AMDDebugOutputCallback",
            "org.lwjgl.opengl.ARBDebugOutputCallback"
        )

        private val SCALAR_TYPES = setOf("int", "long", "float", "double", "boolean", "byte", "short", "char")
        private val STRING_TYPES = setOf("java.lang.CharSequence", "java.lang.String")

        private val PROGRAM_OPERATIONS = mapOf(
            ("GL20" to "glCreateProgram") to "program_create",
            ("ARBShaderObjects" to "glCreateProgramObjectARB") to "program_create",
            ("GL41" to "glCreateShaderProgram") to "program_create_linked",
            ("ARBSeparateShaderObjects" to "glCreateShaderProgram") to "program_create_linked",
            ("EXTSeparateShaderObjects" to "glCreateShaderProgramEXT") to "program_create_linked",
            ("GL20" to "glGetUniformLocation") to "uniform_location",
            ("ARBShaderObjects" to "glGetUniformLocationARB") to "uniform_location",
            ("GL20" to "glLinkProgram") to "program_link",
            ("ARBShaderObjects" to "glLinkProgramARB") to "program_link",
            ("GL20" to "glDeleteProgram") to "program_delete",
            ("ARBShaderObjects" to "glDeleteObjectARB") to "program_delete",
            ("GL41" to "glProgramBinary") to "program_binary",
            ("ARBGetProgramBinary" to "glProgramBinary") to "program_binary"
        )

    }

}
