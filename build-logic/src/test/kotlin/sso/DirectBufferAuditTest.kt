package sso

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

class DirectBufferAuditTest {

    @Test
    fun detectsRawDirectAllocationsAndUnmanagedArenaCreation() {
        val bytes = generateTestClassBytes()
        val sites = DirectBufferBytecodeScanner.scanClassBytes(bytes)
        val rawTargets = sites.filter { it.kind == AllocationKind.RAW_DIRECT_ALLOCATION }
            .map { "${it.targetOwner}.${it.targetMember}" }
            .toSet()
        val arenaTargets = sites.filter { it.kind == AllocationKind.UNMANAGED_ARENA_CREATION }
            .map { "${it.targetOwner}.${it.targetMember}" }
            .toSet()

        assertEquals(
            setOf(
                "java.nio.ByteBuffer.allocateDirect",
                "org.lwjgl.BufferUtils.createByteBuffer",
                "org.lwjgl.system.MemoryUtil.memAlloc",
                "org.lwjgl.system.MemoryUtil.memAlignedAlloc"
            ),
            rawTargets
        )
        assertEquals(setOf("java.lang.foreign.Arena.ofShared"), arenaTargets)
    }

    @Test
    fun ignoresHeapAllocationAndMemoryAddressQueries() {
        val cw = ClassWriter(0)
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "demo/SafeCaller", null, "java/lang/Object", null)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "safe", "()V", null, null)
        mv.visitCode()
        mv.visitIntInsn(Opcodes.SIPUSH, 256)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/nio/ByteBuffer", "allocate", "(I)Ljava/nio/ByteBuffer;", false)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/lwjgl/system/MemoryUtil", "memAddress", "(Ljava/nio/ByteBuffer;)J", false)
        mv.visitInsn(Opcodes.POP2)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(2, 0)
        mv.visitEnd()
        cw.visitEnd()

        assertTrue(DirectBufferBytecodeScanner.scanClassBytes(cw.toByteArray()).isEmpty())
    }

    private fun generateTestClassBytes(): ByteArray {
        val cw = ClassWriter(0)
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "demo/BadCaller", null, "java/lang/Object", null)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "bad", "()V", null, null)
        mv.visitCode()
        mv.visitIntInsn(Opcodes.SIPUSH, 64)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/nio/ByteBuffer", "allocateDirect", "(I)Ljava/nio/ByteBuffer;", false)
        mv.visitInsn(Opcodes.POP)
        mv.visitIntInsn(Opcodes.SIPUSH, 64)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/lwjgl/BufferUtils", "createByteBuffer", "(I)Ljava/nio/ByteBuffer;", false)
        mv.visitInsn(Opcodes.POP)
        mv.visitIntInsn(Opcodes.SIPUSH, 64)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/lwjgl/system/MemoryUtil", "memAlloc", "(I)Ljava/nio/ByteBuffer;", false)
        mv.visitInsn(Opcodes.POP)
        mv.visitIntInsn(Opcodes.SIPUSH, 64)
        mv.visitIntInsn(Opcodes.SIPUSH, 64)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/lwjgl/system/MemoryUtil", "memAlignedAlloc", "(II)Ljava/nio/ByteBuffer;", false)
        mv.visitInsn(Opcodes.POP)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/foreign/Arena", "ofShared", "()Ljava/lang/foreign/Arena;", true)
        mv.visitInsn(Opcodes.POP)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(2, 0)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

}
