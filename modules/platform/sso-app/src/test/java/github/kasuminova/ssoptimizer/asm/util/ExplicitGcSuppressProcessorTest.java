package github.kasuminova.ssoptimizer.asm.util;

import github.kasuminova.ssoptimizer.common.runtime.ExplicitGcGuard;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.util.CheckClassAdapter;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExplicitGcSuppressProcessorTest {
    private final ExplicitGcSuppressProcessor processor = new ExplicitGcSuppressProcessor();

    @Test
    void rewritesSystemGcAndRuntimeGcWithValidBytecode() {
        final byte[] input = buildCombinedCaller("test/ExplicitGcCaller");
        final byte[] output = processor.process(input);
        assertNotNull(output);

        final StringWriter verifyLog = new StringWriter();
        CheckClassAdapter.verify(new ClassReader(output), getClass().getClassLoader(), false, new PrintWriter(verifyLog));
        assertEquals("", verifyLog.toString(), "改写后的字节码未通过 ASM 校验");

        final List<String> calls = collectMethodCalls(output);
        assertEquals(List.of(
                Opcodes.INVOKESTATIC + ":" + ExplicitGcSuppressProcessor.GUARD_OWNER + ".suppressSystemGc()V",
                Opcodes.INVOKESTATIC + ":java/lang/Runtime.getRuntime()Ljava/lang/Runtime;",
                Opcodes.INVOKESTATIC + ":" + ExplicitGcSuppressProcessor.GUARD_OWNER + ".suppressRuntimeGc(Ljava/lang/Runtime;)V"
        ), calls);
    }

    @Test
    void guardSuppressesAndPreservesNullCheckSemantics() {
        final long before = ExplicitGcGuard.suppressedCount();
        ExplicitGcGuard.suppressSystemGc();
        ExplicitGcGuard.suppressRuntimeGc(Runtime.getRuntime());
        assertTrue(ExplicitGcGuard.suppressedCount() >= before + 2L);
        assertThrows(NullPointerException.class, () -> ExplicitGcGuard.suppressRuntimeGc(null));
    }

    @Test
    void skipsSelfPackageClasses() {
        final byte[] input = buildCombinedCaller("github/kasuminova/ssoptimizer/sample/SelfGcCaller");
        assertNull(processor.process(input));
    }

    @Test
    void ignoresUnmatchedMethodsAndOwners() {
        final byte[] unrelated = buildCustomCall("test/NoGcCaller", Opcodes.INVOKESTATIC, "java/lang/System", "nanoTime", "()J");
        assertNull(processor.process(unrelated));

        final byte[] customOwner = buildCustomCall("test/CustomGcCaller", Opcodes.INVOKESTATIC, "test/CustomSystem", "gc", "()V");
        assertNull(processor.process(customOwner));

        final byte[] wrongDesc = buildCustomCall("test/WrongDescGcCaller", Opcodes.INVOKESTATIC, "java/lang/System", "gc", "(I)V");
        assertNull(processor.process(wrongDesc));
    }

    private static byte[] buildCombinedCaller(final String className) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, className, null, "java/lang/Object", null);
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "()V", null, null);
        mv.visitCode();
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "gc", "()V", false);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Runtime", "getRuntime", "()Ljava/lang/Runtime;", false);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Runtime", "gc", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(1, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] buildCustomCall(final String className,
                                          final int opcode,
                                          final String owner,
                                          final String methodName,
                                          final String desc) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, className, null, "java/lang/Object", null);
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "call", "()V", null, null);
        mv.visitCode();
        if ("(I)V".equals(desc)) {
            mv.visitInsn(Opcodes.ICONST_0);
        }
        mv.visitMethodInsn(opcode, owner, methodName, desc, false);
        if ("()J".equals(desc)) {
            mv.visitInsn(Opcodes.POP2);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(2, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static List<String> collectMethodCalls(final byte[] bytecode) {
        final List<String> calls = new ArrayList<>();
        new ClassReader(bytecode).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(final int access,
                                             final String name,
                                             final String descriptor,
                                             final String signature,
                                             final String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(final int opcode,
                                                final String owner,
                                                final String methodName,
                                                final String methodDesc,
                                                final boolean isInterface) {
                        calls.add(opcode + ":" + owner + "." + methodName + methodDesc);
                    }
                };
            }
        }, 0);
        return calls;
    }
}
