package github.kasuminova.ssoptimizer.bootstrap;

import github.kasuminova.ssoptimizer.asm.math.FastMathHypotProcessor;
import github.kasuminova.ssoptimizer.asm.util.ColorCtorSanitizeProcessor;
import github.kasuminova.ssoptimizer.asm.util.ExplicitGcSuppressProcessor;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsmClassReadersTest {

    private static final int CORRUPT_START_PC = 65459;

    @Test
    void readClassNodeSkipsCorruptLocalVariableTableOffset() {
        final byte[] valid = buildSampleClass("example/CorruptLvt", true, false);
        final byte[] corrupted = corruptCodeDebugTableStartPc(valid, "LocalVariableTable", CORRUPT_START_PC);

        assertThrows(ArrayIndexOutOfBoundsException.class,
                () -> new ClassReader(corrupted).accept(new ClassNode(Opcodes.ASM9), 0));

        final ClassNode node = AsmClassReaders.readClassNode(new ClassReader(corrupted), "example/CorruptLvt", 0);
        assertEquals("example/CorruptLvt", node.name);
        assertTrue(node.methods.stream().anyMatch(m -> "compute".equals(m.name)));
    }

    @Test
    void readClassNodeSkipsCorruptLineNumberTableOffset() {
        final byte[] valid = buildSampleClass("example/CorruptLnt", false, true);
        final byte[] corrupted = corruptCodeDebugTableStartPc(valid, "LineNumberTable", CORRUPT_START_PC);

        assertThrows(ArrayIndexOutOfBoundsException.class,
                () -> new ClassReader(corrupted).accept(new ClassNode(Opcodes.ASM9), 0));

        final ClassNode node = AsmClassReaders.readClassNode(new ClassReader(corrupted), "example/CorruptLnt", 0);
        assertEquals("example/CorruptLnt", node.name);
        assertTrue(node.methods.stream().anyMatch(m -> "compute".equals(m.name)));
    }

    @Test
    void globalProcessorsRewriteClassesWithCorruptLocalVariableTable() {
        final byte[] valid = buildSampleClass("example/CorruptGlobalTarget", true, false);
        final byte[] corrupted = corruptCodeDebugTableStartPc(valid, "LocalVariableTable", CORRUPT_START_PC);

        final byte[] hypotOut = new FastMathHypotProcessor().process(corrupted);
        assertNotNull(hypotOut);
        assertTrue(containsMethodCall(hypotOut, FastMathHypotProcessor.FAST_MATH_OWNER, "hypot"));

        final byte[] gcOut = new ExplicitGcSuppressProcessor().process(corrupted);
        assertNotNull(gcOut);
        assertTrue(containsMethodCall(gcOut, ExplicitGcSuppressProcessor.GUARD_OWNER,
                ExplicitGcSuppressProcessor.SUPPRESS_SYSTEM_NAME));

        final byte[] colorOut = new ColorCtorSanitizeProcessor().process(corrupted);
        assertNotNull(colorOut);
        assertTrue(containsMethodCall(colorOut, ColorCtorSanitizeProcessor.HELPER_OWNER, "create"));
    }

    @Test
    void alreadySkippingDebugRethrowsIndexOutOfBoundsException() {
        final byte[] valid = buildSampleClass("example/AlreadySkipping", false, false);
        final ClassReader reader = new ClassReader(valid);
        assertThrows(IndexOutOfBoundsException.class, () -> AsmClassReaders.acceptSkippingCorruptDebug(
                reader,
                "example/AlreadySkipping",
                ClassReader.SKIP_DEBUG,
                () -> new Object(),
                state -> new org.objectweb.asm.ClassVisitor(Opcodes.ASM9) {

                    @Override
                    public void visitEnd() {
                        throw new ArrayIndexOutOfBoundsException("boom");
                    }

                }
        ));
    }

    private static boolean containsMethodCall(final byte[] classBytes, final String owner, final String name) {
        final ClassNode node = new ClassNode(Opcodes.ASM9);
        assertDoesNotThrow(() -> new ClassReader(classBytes).accept(node, 0));
        for (final MethodNode method : node.methods) {
            for (final AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && owner.equals(call.owner) && name.equals(call.name)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static byte[] buildSampleClass(final String internalName,
                                           final boolean withLocalVariable,
                                           final boolean withLineNumber) {
        final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);

        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                "compute", "(DD)Ljava/awt/Color;", null, null);
        mv.visitCode();
        final Label start = new Label();
        final Label end = new Label();
        mv.visitLabel(start);
        if (withLineNumber) {
            mv.visitLineNumber(42, start);
        }
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "gc", "()V", false);
        mv.visitVarInsn(Opcodes.DLOAD, 0);
        mv.visitVarInsn(Opcodes.DLOAD, 2);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Math", "hypot", "(DD)D", false);
        mv.visitInsn(Opcodes.POP2);
        mv.visitTypeInsn(Opcodes.NEW, "java/awt/Color");
        mv.visitInsn(Opcodes.DUP);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitInsn(Opcodes.ICONST_2);
        mv.visitInsn(Opcodes.ICONST_3);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/awt/Color", "<init>", "(III)V", false);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitLabel(end);
        if (withLocalVariable) {
            mv.visitLocalVariable("x", "D", null, start, end, 0);
        }
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * 按 JVM class 文件结构定位指定 Code 调试属性，并将首条记录的 start_pc 改写为指定值。
     */
    private static byte[] corruptCodeDebugTableStartPc(final byte[] bytes,
                                                       final String attrName,
                                                       final int badStartPc) {
        final byte[] copy = bytes.clone();
        final int cpCount = readU2(copy, 8);
        final String[] utf8 = new String[cpCount];
        int pos = 10;
        for (int i = 1; i < cpCount; i++) {
            final int tag = copy[pos++] & 0xFF;
            switch (tag) {
                case 1 -> {
                    final int len = readU2(copy, pos);
                    pos += 2;
                    utf8[i] = new String(copy, pos, len, StandardCharsets.UTF_8);
                    pos += len;
                }
                case 7, 8, 16, 19, 20 -> pos += 2;
                case 15 -> pos += 3;
                case 3, 4, 9, 10, 11, 12, 17, 18 -> pos += 4;
                case 5, 6 -> {
                    pos += 8;
                    i++;
                }
                default -> throw new AssertionError("Unknown constant pool tag: " + tag);
            }
        }
        // access_flags(2) + this_class(2) + super_class(2)
        pos += 6;
        final int interfacesCount = readU2(copy, pos);
        pos += 2 + interfacesCount * 2;
        final int fieldsCount = readU2(copy, pos);
        pos += 2;
        for (int i = 0; i < fieldsCount; i++) {
            pos += 6;
            pos = skipAttrs(copy, pos);
        }
        final int methodsCount = readU2(copy, pos);
        pos += 2;
        for (int i = 0; i < methodsCount; i++) {
            pos += 6;
            final int attrCount = readU2(copy, pos);
            pos += 2;
            for (int a = 0; a < attrCount; a++) {
                final int nameIdx = readU2(copy, pos);
                final int attrLen = readU4(copy, pos + 2);
                pos += 6;
                if ("Code".equals(utf8[nameIdx])) {
                    int cpos = pos + 4; // max_stack + max_locals
                    final int codeLen = readU4(copy, cpos);
                    cpos += 4 + codeLen;
                    final int exLen = readU2(copy, cpos);
                    cpos += 2 + exLen * 8;
                    final int subAttrs = readU2(copy, cpos);
                    cpos += 2;
                    for (int s = 0; s < subAttrs; s++) {
                        final int subName = readU2(copy, cpos);
                        final int subLen = readU4(copy, cpos + 2);
                        cpos += 6;
                        if (attrName.equals(utf8[subName])) {
                            final int entryCount = readU2(copy, cpos);
                            assertTrue(entryCount > 0);
                            copy[cpos + 2] = (byte) ((badStartPc >>> 8) & 0xFF);
                            copy[cpos + 3] = (byte) (badStartPc & 0xFF);
                            return copy;
                        }
                        cpos += subLen;
                    }
                }
                pos += attrLen;
            }
        }
        throw new AssertionError("Attribute not found in Code: " + attrName);
    }

    private static int skipAttrs(final byte[] data, int pos) {
        final int count = readU2(data, pos);
        pos += 2;
        for (int i = 0; i < count; i++) {
            final int len = readU4(data, pos + 2);
            pos += 6 + len;
        }
        return pos;
    }

    private static int readU2(final byte[] data, final int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static int readU4(final byte[] data, final int offset) {
        return ((data[offset] & 0xFF) << 24)
                | ((data[offset + 1] & 0xFF) << 16)
                | ((data[offset + 2] & 0xFF) << 8)
                | (data[offset + 3] & 0xFF);
    }

}
