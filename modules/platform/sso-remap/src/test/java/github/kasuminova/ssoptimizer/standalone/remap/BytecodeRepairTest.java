package github.kasuminova.ssoptimizer.standalone.remap;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.LdcInsnNode;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BytecodeRepairTest {

    @Test
    void invalidDeclarationsAndOrphanConstantPoolReferencesAreRemovedWithoutChangingStrings() {
        final ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "example/Record", null, "java/lang/Object", null);
        writer.newMethod("example/Unused", "orphan.invalid", "()V", false);
        final var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "bad.name", "()Ljava/lang/String;", null, null);
        method.visitCode();
        method.visitLdcInsn("bad.name");
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(1, 0);
        method.visitEnd();
        writer.visitEnd();
        final byte[] original = writer.toByteArray();
        final byte[] repaired = BytecodeRepair.rewrite(original, new ClassHierarchy(), 0);
        final var node = ArchivePreparationTest.node(repaired);
        assertEquals(BytecodeRepair.memberName("bad.name", true), node.methods.getFirst().name);
        assertEquals("bad.name", ((LdcInsnNode) node.methods.getFirst().instructions.getFirst()).cst);
        final ClassReader reader = new ClassReader(repaired);
        final char[] chars = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); i++) {
            final int offset = reader.getItem(i);
            if (offset != 0 && reader.readByte(offset - 1) == 12) {
                final String name = reader.readUTF8(offset, chars);
                assertEquals(name, BytecodeRepair.memberName(name, true));
            }
        }
        class Definer extends ClassLoader {

            Class<?> define(final byte[] bytes) {
                return defineClass(null, bytes, 0, bytes.length);
            }

        }
        assertThrows(ClassFormatError.class, () -> new Definer().define(original));
        assertDoesNotThrow(() -> new Definer().define(repaired));
    }

    @Test
    void framesMergeUsingActualJdkHierarchy() {
        final ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "example/Merge", null, "java/lang/Object", null);
        final var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "choose",
                "(ZLjava/net/URLClassLoader;Ljava/security/SecureClassLoader;)Ljava/lang/ClassLoader;", null, null);
        final Label other = new Label();
        final Label end = new Label();
        method.visitCode();
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitJumpInsn(Opcodes.IFEQ, other);
        method.visitVarInsn(Opcodes.ALOAD, 1);
        method.visitJumpInsn(Opcodes.GOTO, end);
        method.visitLabel(other);
        method.visitVarInsn(Opcodes.ALOAD, 2);
        method.visitLabel(end);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(1, 3);
        method.visitEnd();
        writer.visitEnd();
        final var result = ArchivePreparationTest.node(BytecodeRepair.rewrite(writer.toByteArray(), new ClassHierarchy(), 0));
        assertTrue(Arrays.stream(result.methods.getFirst().instructions.toArray())
                .filter(instruction -> instruction instanceof FrameNode).map(instruction -> (FrameNode) instruction)
                .anyMatch(frame -> frame.stack != null && frame.stack.equals(java.util.List.of("java/security/SecureClassLoader"))));
    }

    @Test
    void nestedMetadataAndArrayCovarianceAreRebuilt() {
        final ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "named/Outer$Inner", null, "java/lang/Object", null);
        writer.visitInnerClass("named/Outer$Inner", "old/Outer", "old", Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC);
        writer.visitInnerClass("named/Flat", "named/Outer", "old-flat", Opcodes.ACC_PUBLIC);
        writer.visitEnd();
        final var node = ArchivePreparationTest.node(BytecodeRepair.rewrite(writer.toByteArray(), new ClassHierarchy(), 0));
        assertEquals("named/Outer", node.innerClasses.getFirst().outerName);
        assertEquals("Inner", node.innerClasses.getFirst().innerName);
        assertEquals("Flat", node.innerClasses.get(1).innerName);
        final ClassHierarchy hierarchy = new ClassHierarchy();
        assertEquals("[Ljava/lang/Object;", hierarchy.commonType("[[I", "[[Ljava/lang/String;", 0));
        assertEquals("java/lang/Object", hierarchy.commonType("[I", "[J", 0));
        assertTrue(hierarchy.isAssignable("java/lang/Cloneable", "[I", 0));
        assertThrows(IllegalArgumentException.class, () -> hierarchy.commonType("missing/One", "missing/Two", 0));
    }

    @Test
    void repairsMalformedStackMapTableWithComputedFrames() {
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        writer.visit(Opcodes.V1_7, Opcodes.ACC_PUBLIC, "example/CorruptFrame", null, "java/lang/Object", null);
        final var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "sum", "(I)I", null, null);
        final Label loop = new Label();
        final Label end = new Label();
        method.visitCode();
        method.visitInsn(Opcodes.ICONST_0);
        method.visitVarInsn(Opcodes.ISTORE, 1);
        method.visitLabel(loop);
        method.visitVarInsn(Opcodes.ILOAD, 1);
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitJumpInsn(Opcodes.IF_ICMPGE, end);
        method.visitIincInsn(1, 1);
        method.visitJumpInsn(Opcodes.GOTO, loop);
        method.visitLabel(end);
        method.visitVarInsn(Opcodes.ILOAD, 1);
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(2, 2);
        method.visitEnd();
        writer.visitEnd();

        final byte[] valid = writer.toByteArray();
        final byte[] corrupted = valid.clone();
        // 篡改 StackMapTable 首个 frame_type 为未定义保留值 200 (0xC8)
        int replaced = 0;
        for (int i = corrupted.length - 3; i > 10; i--) {
            if (corrupted[i - 2] == 0 && corrupted[i - 1] == 2) {
                corrupted[i] = (byte) 0xC8;
                replaced++;
                break;
            }
        }
        assertEquals(1, replaced);
        assertThrows(IllegalArgumentException.class, () -> ArchivePreparationTest.node(corrupted));

        final byte[] repaired = BytecodeRepair.repairMalformedStackMapTable(corrupted, new ClassHierarchy(), 0);
        assertDoesNotThrow(() -> ArchivePreparationTest.node(repaired));
        class Definer extends ClassLoader {

            Class<?> defineAndResolve(final byte[] bytes) {
                final Class<?> c = defineClass(null, bytes, 0, bytes.length);
                resolveClass(c);
                return c;
            }

        }
        assertDoesNotThrow(() -> new Definer().defineAndResolve(repaired));

        // 同样验证 Java 5 类中意外携带的损坏 StackMapTable 会被直接剥离
        final byte[] legacyCorrupted = corrupted.clone();
        legacyCorrupted[6] = 0;
        legacyCorrupted[7] = 49;
        final byte[] legacyRepaired = BytecodeRepair.repairMalformedStackMapTable(legacyCorrupted, new ClassHierarchy(), 0);
        assertDoesNotThrow(() -> ArchivePreparationTest.node(legacyRepaired));
        assertDoesNotThrow(() -> new Definer().defineAndResolve(legacyRepaired));
    }

    @Test
    void handlesMalformedLocalVariableTableOnRewriteAndFrameRepair() {
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        writer.visit(Opcodes.V1_7, Opcodes.ACC_PUBLIC, "example/CorruptLvtRemap", null, "java/lang/Object", null);
        final var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "bad.sum", "(I)I", null, null);
        final Label start = new Label();
        final Label loop = new Label();
        final Label end = new Label();
        method.visitCode();
        method.visitLabel(start);
        method.visitInsn(Opcodes.ICONST_0);
        method.visitVarInsn(Opcodes.ISTORE, 1);
        method.visitLabel(loop);
        method.visitVarInsn(Opcodes.ILOAD, 1);
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitJumpInsn(Opcodes.IF_ICMPGE, end);
        method.visitIincInsn(1, 1);
        method.visitJumpInsn(Opcodes.GOTO, loop);
        method.visitLabel(end);
        method.visitVarInsn(Opcodes.ILOAD, 1);
        method.visitInsn(Opcodes.IRETURN);
        method.visitLocalVariable("n", "I", null, start, end, 0);
        method.visitMaxs(2, 2);
        method.visitEnd();
        writer.visitEnd();

        final byte[] corrupted = corruptLocalVariableTableStartPc(writer.toByteArray(), 65459);
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> ArchivePreparationTest.node(corrupted));

        final byte[] frameRepaired = BytecodeRepair.repairMalformedStackMapTable(corrupted, new ClassHierarchy(), 0);
        assertDoesNotThrow(() -> ArchivePreparationTest.node(frameRepaired));

        final byte[] rewritten = BytecodeRepair.rewrite(corrupted, new ClassHierarchy(), 0);
        final var node = ArchivePreparationTest.node(rewritten);
        assertEquals(BytecodeRepair.memberName("bad.sum", true), node.methods.getFirst().name);
        class Definer extends ClassLoader {

            Class<?> defineAndResolve(final byte[] bytes) {
                final Class<?> c = defineClass(null, bytes, 0, bytes.length);
                resolveClass(c);
                return c;
            }

        }
        assertDoesNotThrow(() -> new Definer().defineAndResolve(rewritten));
    }

    private static byte[] corruptLocalVariableTableStartPc(final byte[] bytes, final int badStartPc) {
        final byte[] copy = bytes.clone();
        final int cpCount = ((copy[8] & 0xFF) << 8) | (copy[9] & 0xFF);
        final String[] utf8 = new String[cpCount];
        int pos = 10;
        for (int i = 1; i < cpCount; i++) {
            final int tag = copy[pos++] & 0xFF;
            switch (tag) {
                case 1 -> {
                    final int len = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
                    pos += 2;
                    utf8[i] = new String(copy, pos, len, java.nio.charset.StandardCharsets.UTF_8);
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
        pos += 6;
        final int interfacesCount = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
        pos += 2 + interfacesCount * 2;
        final int fieldsCount = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
        pos += 2;
        for (int i = 0; i < fieldsCount; i++) {
            pos += 6;
            final int attrCount = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
            pos += 2;
            for (int a = 0; a < attrCount; a++) {
                final int len = ((copy[pos + 2] & 0xFF) << 24) | ((copy[pos + 3] & 0xFF) << 16)
                        | ((copy[pos + 4] & 0xFF) << 8) | (copy[pos + 5] & 0xFF);
                pos += 6 + len;
            }
        }
        final int methodsCount = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
        pos += 2;
        for (int i = 0; i < methodsCount; i++) {
            pos += 6;
            final int attrCount = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
            pos += 2;
            for (int a = 0; a < attrCount; a++) {
                final int nameIdx = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
                final int attrLen = ((copy[pos + 2] & 0xFF) << 24) | ((copy[pos + 3] & 0xFF) << 16)
                        | ((copy[pos + 4] & 0xFF) << 8) | (copy[pos + 5] & 0xFF);
                pos += 6;
                if ("Code".equals(utf8[nameIdx])) {
                    int cpos = pos + 4;
                    final int codeLen = ((copy[cpos] & 0xFF) << 24) | ((copy[cpos + 1] & 0xFF) << 16)
                            | ((copy[cpos + 2] & 0xFF) << 8) | (copy[cpos + 3] & 0xFF);
                    cpos += 4 + codeLen;
                    final int exLen = ((copy[cpos] & 0xFF) << 8) | (copy[cpos + 1] & 0xFF);
                    cpos += 2 + exLen * 8;
                    final int subAttrs = ((copy[cpos] & 0xFF) << 8) | (copy[cpos + 1] & 0xFF);
                    cpos += 2;
                    for (int s = 0; s < subAttrs; s++) {
                        final int subName = ((copy[cpos] & 0xFF) << 8) | (copy[cpos + 1] & 0xFF);
                        final int subLen = ((copy[cpos + 2] & 0xFF) << 24) | ((copy[cpos + 3] & 0xFF) << 16)
                                | ((copy[cpos + 4] & 0xFF) << 8) | (copy[cpos + 5] & 0xFF);
                        cpos += 6;
                        if ("LocalVariableTable".equals(utf8[subName])) {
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
        throw new AssertionError("LocalVariableTable not found");
    }

}
