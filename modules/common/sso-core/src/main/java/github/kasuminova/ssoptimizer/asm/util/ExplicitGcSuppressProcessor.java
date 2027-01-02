package github.kasuminova.ssoptimizer.asm.util;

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
 * 将 Launch 域与模组字节码中的 {@code System.gc()} 及 {@code Runtime.gc()} 调用重定向到 {@code ExplicitGcGuard}。
 * 调用方分布于游戏本体与开放的第三方模组集合中，Mixin 无法逐类声明，故通过全局 ASM 处理器改写。
 * JDK {@code java.base} 模块不经 LaunchClassLoader，{@code java.nio.Bits.reserveMemory} 的堆外内存回收不受影响。
 */
public final class ExplicitGcSuppressProcessor implements AsmClassProcessor {

    public static final String GUARD_OWNER           = "github/kasuminova/ssoptimizer/common/runtime/ExplicitGcGuard";
    public static final String SUPPRESS_SYSTEM_NAME  = "suppressSystemGc";
    public static final String SUPPRESS_SYSTEM_DESC  = "()V";
    public static final String SUPPRESS_RUNTIME_NAME = "suppressRuntimeGc";
    public static final String SUPPRESS_RUNTIME_DESC = "(Ljava/lang/Runtime;)V";

    private static final String SELF_PACKAGE_PREFIX = "github/kasuminova/ssoptimizer/";

    private static final String SYSTEM_OWNER  = "java/lang/System";
    private static final String RUNTIME_OWNER = "java/lang/Runtime";
    private static final String GC_NAME       = "gc";
    private static final String GC_DESC       = "()V";

    // UTF-8 常量池条目头（tag=1, length=2）加方法名 "gc"，用于廉价预过滤
    private static final byte[] GC_UTF8_ENTRY = new byte[] {0x01, 0x00, 0x02, 'g', 'c'};
    private static final byte[] SYSTEM_BYTES  = SYSTEM_OWNER.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] RUNTIME_BYTES = RUNTIME_OWNER.getBytes(StandardCharsets.US_ASCII);

    static {
        warmUp();
    }

    @Override
    public byte @Nullable [] process(final byte[] classfileBuffer) {
        if (!containsBytes(classfileBuffer, GC_UTF8_ENTRY)) {
            return null;
        }
        if (!containsBytes(classfileBuffer, SYSTEM_BYTES) && !containsBytes(classfileBuffer, RUNTIME_BYTES)) {
            return null;
        }

        final ClassReader reader = new ClassReader(classfileBuffer);
        final String className = reader.getClassName();
        if (className == null || className.startsWith(SELF_PACKAGE_PREFIX)) {
            return null;
        }

        // 操作数栈深度与类型形态完全不变，直接复用常量池并跳过帧重算。
        final RewritePass pass = AsmClassReaders.acceptSkippingCorruptDebug(
                reader,
                className,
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
                    if (GC_NAME.equals(methodName) && GC_DESC.equals(methodDesc)) {
                        if (opcode == Opcodes.INVOKESTATIC && SYSTEM_OWNER.equals(owner)) {
                            changed = true;
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, GUARD_OWNER,
                                    SUPPRESS_SYSTEM_NAME, SUPPRESS_SYSTEM_DESC, false);
                            return;
                        }
                        if (opcode == Opcodes.INVOKEVIRTUAL && RUNTIME_OWNER.equals(owner)) {
                            changed = true;
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, GUARD_OWNER,
                                    SUPPRESS_RUNTIME_NAME, SUPPRESS_RUNTIME_DESC, false);
                            return;
                        }
                    }
                    super.visitMethodInsn(opcode, owner, methodName, methodDesc, isInterface);
                }

            };
        }

    }

    private static void warmUp() {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_FINAL,
                "warmup/ExplicitGcSuppressWarmup", null, "java/lang/Object", null);
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "run", "()V", null, null);
        mv.visitCode();
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, SYSTEM_OWNER, GC_NAME, GC_DESC, false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        new ExplicitGcSuppressProcessor().process(cw.toByteArray());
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
