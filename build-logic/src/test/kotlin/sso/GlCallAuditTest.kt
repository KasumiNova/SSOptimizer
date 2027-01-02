package sso

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes

class GlCallAuditTest {

    @Test
    fun scansDirectMethodFieldInvokeDynamicAndConstantDynamicGlTargets() {
        val bytes = generateSampleClass(
            internalName = "example/render/SampleCaller\$Inner",
            emitMethodCall = true,
            emitFieldAccess = true,
            emitInvokeDynamic = true,
            emitConstantDynamic = true
        )

        val sites = GlCallBytecodeScanner.scanClassBytes(bytes)
        assertEquals(4, sites.size)
        assertEquals("example.render.SampleCaller", GlCallBytecodeScanner.topLevelClassName(sites.first().sourceClass))
        assertTrue(sites.any { it.targetOwner == "org.lwjgl.opengl.GL11" && it.targetMember == "glBindTexture" })
        assertTrue(sites.any { it.targetOwner == "org.lwjgl.opengl.GLContext" && it.targetMember == "capabilities" })
        assertTrue(sites.any { it.targetOwner == "org.lwjgl.util.glu.GLU" && it.targetMember == "gluErrorString" })
        assertTrue(sites.any { it.targetOwner == "org.lwjgl.opengl.GL15" && it.targetMember == "glGenBuffers" })
    }

    @Test
    fun ignoresNonGlCalls() {
        val bytes = generateSampleClass(
            internalName = "example/render/CleanCaller",
            emitMethodCall = false,
            emitFieldAccess = false,
            emitInvokeDynamic = false,
            emitConstantDynamic = false
        )

        val sites = GlCallBytecodeScanner.scanClassBytes(bytes)
        assertTrue(sites.isEmpty())
    }

    @Test
    fun scansForbiddenBridgeMirrorAndOpenGlCallsInSsoRender() {
        val cw = ClassWriter(0)
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "example/render/MirrorCaller", null, "java/lang/Object", null)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "()V", null, null)
        mv.visitCode()
        mv.visitMethodInsn(
            Opcodes.INVOKESTATIC,
            "github/kasuminova/flare2d/bridge/opengl/mirror/GL11",
            "glPushMatrix",
            "()V",
            false
        )
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/lwjgl/util/glu/GLU", "gluNewTess", "()Ljava/lang/Object;", false)
        mv.visitInsn(Opcodes.POP)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(2, 0)
        mv.visitEnd()
        cw.visitEnd()

        val forbidden = GlCallBytecodeScanner.scanClassBytes(cw.toByteArray(), AuditGlCallsTask.SSO_RENDER_FORBIDDEN_PREFIXES)
        assertEquals(1, forbidden.size)
        assertEquals("github.kasuminova.flare2d.bridge.opengl.mirror.GL11", forbidden.first().targetOwner)
        assertEquals("glPushMatrix", forbidden.first().targetMember)
    }

    @Test
    fun rejectsMalformedNullWildcardNestedDuplicateAndInvalidPhaseInAllowlist() {
        assertThrows(IllegalArgumentException::class.java) {
            GlCallAuditAllowlistParser.parseJson("""{"entries":[null]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlCallAuditAllowlistParser.parseJson(
                """{"entries":[{"module":":modules:features:sso-render","className":"example.*","category":"bridge-mirror","targetPhase":"keep","responsibility":"r","verifyScope":"T1"}]}"""
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlCallAuditAllowlistParser.parseJson(
                """{"entries":[{"module":":modules:features:sso-render","className":"example.Foo${'$'}Bar","category":"bridge-mirror","targetPhase":"keep","responsibility":"r","verifyScope":"T1"}]}"""
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlCallAuditAllowlistParser.parseJson(
                """{"entries":[{"module":":modules:features:sso-render","className":"example.Foo\tBar","category":"bridge-mirror","targetPhase":"keep","responsibility":"r","verifyScope":"T1"}]}"""
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlCallAuditAllowlistParser.parseJson(
                """{"entries":[{"module":":modules:features:sso-render","className":"example.Foo","category":"legacy-migrate","targetPhase":"keep","responsibility":"r","verifyScope":"T1"}]}"""
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlCallAuditAllowlistParser.parseJson(
                """{"entries":[
                    {"module":":modules:features:sso-render","className":"example.Foo","category":"gl-backend","targetPhase":"keep","responsibility":"r","verifyScope":"T1"},
                    {"module":":modules:features:sso-render","className":"example.Foo","category":"gl-backend","targetPhase":"keep","responsibility":"r","verifyScope":"T1"}
                ]}"""
            )
        }
    }

    @Test
    fun evaluatesUnauthorizedStaleDuplicateAndGeneratedMirrorsAccurately() {
        val mod = ":modules:features:sso-render"
        val allowedKey = ModuleClassKey(mod, "example.Allowed")
        val unauthKey = ModuleClassKey(mod, "example.Sneaky")
        val mirrorKey = ModuleClassKey(mod, "example.GenMirror")
        val staleKey = ModuleClassKey(mod, "example.Removed")

        val siteA = GlCallSite("example.Allowed", "draw", "org.lwjgl.opengl.GL11", "glDrawArrays")
        val siteB = GlCallSite("example.Sneaky", "draw", "org.lwjgl.opengl.GL11", "glBegin")
        val siteM = GlCallSite("example.GenMirror", "glFlush", "org.lwjgl.opengl.GL11", "glFlush")

        val allowlist = listOf(
            GlCallAllowlistEntry(mod, "example.Allowed", GlCallCategory.LEGACY_MIGRATE, "P1", "sprite", "T1"),
            GlCallAllowlistEntry(mod, "example.Removed", GlCallCategory.LEGACY_MIGRATE, "P1", "old", "T1"),
            GlCallAllowlistEntry(mod, "example.GenMirror", GlCallCategory.BRIDGE_MIRROR, "keep", "dup", "T4")
        )

        val report = GlCallAuditEvaluator.evaluate(
            scannedCalls = mapOf(
                allowedKey to setOf(siteA),
                unauthKey to setOf(siteB),
                mirrorKey to setOf(siteM)
            ),
            generatedMirrors = setOf(mirrorKey),
            allowlist = allowlist
        )

        assertTrue(report.hasFailures)
        assertEquals(listOf(unauthKey), report.unauthorized.map { it.key })
        assertEquals(setOf(staleKey, mirrorKey), report.staleEntries.map { it.entry.key }.toSet())
        assertEquals(setOf(allowedKey), report.activeEntries.keys.map { it.key }.toSet())
        assertEquals(setOf(mirrorKey), report.generatedMirrorHits)

        assertThrows(IllegalArgumentException::class.java) {
            GlCallAuditEvaluator.evaluate(
                scannedCalls = mapOf(allowedKey to setOf(siteA)),
                generatedMirrors = emptySet(),
                allowlist = listOf(allowlist.first(), allowlist.first())
            )
        }

        val cleanReport = GlCallAuditEvaluator.evaluate(
            scannedCalls = mapOf(allowedKey to setOf(siteA), mirrorKey to setOf(siteM)),
            generatedMirrors = setOf(mirrorKey),
            allowlist = listOf(allowlist.first())
        )
        assertFalse(cleanReport.hasFailures)
    }

    private fun generateSampleClass(
        internalName: String,
        emitMethodCall: Boolean,
        emitFieldAccess: Boolean,
        emitInvokeDynamic: Boolean,
        emitConstantDynamic: Boolean
    ): ByteArray {
        val cw = ClassWriter(0)
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "()V", null, null)
        mv.visitCode()
        if (emitMethodCall) {
            mv.visitInsn(Opcodes.ICONST_0)
            mv.visitInsn(Opcodes.ICONST_0)
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/lwjgl/opengl/GL11", "glBindTexture", "(II)V", false)
        }
        if (emitFieldAccess) {
            mv.visitFieldInsn(Opcodes.GETSTATIC, "org/lwjgl/opengl/GLContext", "capabilities", "Ljava/lang/Object;")
            mv.visitInsn(Opcodes.POP)
        }
        if (emitInvokeDynamic) {
            val bsm = Handle(
                Opcodes.H_INVOKESTATIC,
                "java/lang/invoke/LambdaMetafactory",
                "metafactory",
                "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",
                false
            )
            val target = Handle(
                Opcodes.H_INVOKESTATIC,
                "org/lwjgl/util/glu/GLU",
                "gluErrorString",
                "(I)Ljava/lang/String;",
                false
            )
            mv.visitInvokeDynamicInsn("apply", "()Ljava/util/function/IntFunction;", bsm, target)
            mv.visitInsn(Opcodes.POP)
        }
        if (emitConstantDynamic) {
            val bsm = Handle(
                Opcodes.H_INVOKESTATIC,
                "java/lang/invoke/ConstantBootstraps",
                "invoke",
                "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;[Ljava/lang/Object;)Ljava/lang/Object;",
                false
            )
            val target = Handle(
                Opcodes.H_INVOKESTATIC,
                "org/lwjgl/opengl/GL15",
                "glGenBuffers",
                "()I",
                false
            )
            mv.visitLdcInsn(ConstantDynamic("buf", "I", bsm, target))
            mv.visitInsn(Opcodes.POP)
        }
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "nanoTime", "()J", false)
        mv.visitInsn(Opcodes.POP2)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(4, 0)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

}
