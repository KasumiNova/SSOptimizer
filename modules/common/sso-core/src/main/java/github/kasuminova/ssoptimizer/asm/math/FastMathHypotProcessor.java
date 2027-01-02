package github.kasuminova.ssoptimizer.asm.math;

import github.kasuminova.ssoptimizer.bootstrap.AsmClassProcessor;
import github.kasuminova.ssoptimizer.bootstrap.AsmClassReaders;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.nio.charset.StandardCharsets;

/**
 * 将 Launch 域与模组字节码中的 {@code Math.hypot(double, double)} 静态调用重定向到 {@code FastMath.hypot}。
 * 目标为 JDK 核心静态方法的开放调用方集合，Mixin 无法逐类声明，故通过全局 ASM 处理器改写。
 */
public final class FastMathHypotProcessor implements AsmClassProcessor {

    public static final String FAST_MATH_OWNER = "github/kasuminova/ssoptimizer/util/math/FastMath";

    private static final String MATH_OWNER        = "java/lang/Math";
    private static final String HYPOT_NAME        = "hypot";
    private static final String HYPOT_DESC        = "(DD)D";
    private static final byte[] PREFILTER_PATTERN = HYPOT_NAME.getBytes(StandardCharsets.US_ASCII);

    static {
        warmUp();
    }

    @Override
    public byte @Nullable [] process(final byte[] classfileBuffer) {
        if (!containsBytes(classfileBuffer, PREFILTER_PATTERN)) {
            return null;
        }
        final ClassReader reader = new ClassReader(classfileBuffer);
        if (FAST_MATH_OWNER.equals(reader.getClassName())) {
            return null;
        }

        // 描述符与栈形态完全不变，复用 reader 常量池并避免帧重算触发额外类加载。
        final RewritePass pass = AsmClassReaders.acceptSkippingCorruptDebug(
                reader,
                reader.getClassName(),
                0,
                () -> new RewritePass(reader),
                RewritePass::visitor
        );
        return pass.visitor.changed ? pass.writer.toByteArray() : null;
    }

    private static final class RewritePass {

        private final ClassWriter    writer;
        private final RewriteVisitor visitor;

        private RewritePass(final ClassReader reader) {
            this.writer = new ClassWriter(reader, 0);
            this.visitor = new RewriteVisitor(this.writer);
        }

        private RewriteVisitor visitor() {
            return visitor;
        }

    }

    private static final class RewriteVisitor extends ClassVisitor {

        private boolean changed;

        private RewriteVisitor(final ClassVisitor cv) {
            super(Opcodes.ASM9, cv);
        }

        @Override
        public @Nullable MethodVisitor visitMethod(final int access,
                                                   final String name,
                                                   final String descriptor,
                                                   final @Nullable String signature,
                                                   final String @Nullable [] exceptions) {
            final MethodVisitor delegate = super.visitMethod(access, name, descriptor, signature, exceptions);
            if (delegate == null) {
                return null;
            }
            return new MethodVisitor(Opcodes.ASM9, delegate) {

                @Override
                public void visitMethodInsn(final int opcode,
                                            final String owner,
                                            final String methodName,
                                            final String methodDesc,
                                            final boolean isInterface) {
                    if (opcode == Opcodes.INVOKESTATIC
                            && MATH_OWNER.equals(owner)
                            && HYPOT_NAME.equals(methodName)
                            && HYPOT_DESC.equals(methodDesc)) {
                        changed = true;
                        super.visitMethodInsn(opcode, FAST_MATH_OWNER, HYPOT_NAME, HYPOT_DESC, false);
                        return;
                    }
                    super.visitMethodInsn(opcode, owner, methodName, methodDesc, isInterface);
                }

            };
        }

    }

    private static void warmUp() {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_FINAL,
                "github/kasuminova/ssoptimizer/asm/math/FastMathHypotWarmup", null, "java/lang/Object", null);
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "call", "(DD)D", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.DLOAD, 0);
        mv.visitVarInsn(Opcodes.DLOAD, 2);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, MATH_OWNER, HYPOT_NAME, HYPOT_DESC, false);
        mv.visitInsn(Opcodes.DRETURN);
        mv.visitMaxs(4, 4);
        mv.visitEnd();
        cw.visitEnd();
        new FastMathHypotProcessor().process(cw.toByteArray());
    }

    private static boolean containsBytes(final byte[] haystack, final byte[] needle) {
        final int limit = haystack.length - needle.length;
        outer : for (int i = 0; i <= limit; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

}
