package github.kasuminova.ssoptimizer.asm.math;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class FastMathHypotProcessorTest {
    private final FastMathHypotProcessor processor = new FastMathHypotProcessor();

    @Test
    void rewritesMathHypotInvokestatic() {
        final byte[] input = buildClassWithInvoke(
                "test/HypotCaller", Opcodes.INVOKESTATIC, "java/lang/Math", "hypot", "(DD)D");
        final byte[] output = processor.process(input);
        assertNotNull(output);

        final List<String> calls = collectMethodCalls(output);
        assertEquals(List.of(FastMathHypotProcessor.FAST_MATH_OWNER + ".hypot(DD)D"), calls);
    }

    @Test
    void skipsSelfClassFastMath() {
        final byte[] input = buildClassWithInvoke(
                FastMathHypotProcessor.FAST_MATH_OWNER, Opcodes.INVOKESTATIC, "java/lang/Math", "hypot", "(DD)D");
        assertNull(processor.process(input));
    }

    @Test
    void returnsNullWhenPrefilterMissesOrNoMatchingSignature() {
        final byte[] withoutHypot = buildClassWithInvoke(
                "test/SqrtCaller", Opcodes.INVOKESTATIC, "java/lang/Math", "sqrt", "(D)D");
        assertNull(processor.process(withoutHypot));

        final byte[] wrongOwner = buildClassWithInvoke(
                "test/OtherHypotCaller", Opcodes.INVOKESTATIC, "test/CustomMath", "hypot", "(DD)D");
        assertNull(processor.process(wrongOwner));

        final byte[] wrongDesc = buildClassWithInvoke(
                "test/FloatHypotCaller", Opcodes.INVOKESTATIC, "java/lang/Math", "hypot", "(FF)F");
        assertNull(processor.process(wrongDesc));
    }

    private static byte[] buildClassWithInvoke(final String className,
                                               final int opcode,
                                               final String owner,
                                               final String methodName,
                                               final String desc) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, className, null, "java/lang/Object", null);
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", desc, null, null);
        mv.visitCode();
        if ("(DD)D".equals(desc)) {
            mv.visitVarInsn(Opcodes.DLOAD, 0);
            mv.visitVarInsn(Opcodes.DLOAD, 2);
            mv.visitMethodInsn(opcode, owner, methodName, desc, false);
            mv.visitInsn(Opcodes.DRETURN);
            mv.visitMaxs(4, 4);
        } else if ("(D)D".equals(desc)) {
            mv.visitVarInsn(Opcodes.DLOAD, 0);
            mv.visitMethodInsn(opcode, owner, methodName, desc, false);
            mv.visitInsn(Opcodes.DRETURN);
            mv.visitMaxs(2, 2);
        } else {
            mv.visitVarInsn(Opcodes.FLOAD, 0);
            mv.visitVarInsn(Opcodes.FLOAD, 1);
            mv.visitMethodInsn(opcode, owner, methodName, desc, false);
            mv.visitInsn(Opcodes.FRETURN);
            mv.visitMaxs(2, 2);
        }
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
                        calls.add(owner + "." + methodName + methodDesc);
                    }
                };
            }
        }, 0);
        return calls;
    }
}
