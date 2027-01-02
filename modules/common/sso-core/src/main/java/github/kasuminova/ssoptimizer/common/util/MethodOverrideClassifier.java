package github.kasuminova.ssoptimizer.common.util;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.io.InputStream;

/**
 * 通过读取字节码判断目标类是否在指定基类之上覆写了非空 void 方法，全程不使用 Java 反射。
 * 无法读取字节码资源（例如动态编译脚本）或遍历异常时保守返回 {@code true}。
 */
public final class MethodOverrideClassifier {

    private static final Logger LOGGER          = Logger.getLogger(MethodOverrideClassifier.class);
    private static final String OBJECT_INTERNAL = "java/lang/Object";

    private MethodOverrideClassifier() {
    }

    public static boolean hasNonEmptyOverride(final Class<?> type,
                                              final String noopBaseInternalName,
                                              final String methodName,
                                              final String methodDesc) {
        final ClassLoader loader = type.getClassLoader();
        return hasNonEmptyOverride(
                internalNameOf(type.getName()),
                noopBaseInternalName,
                methodName,
                methodDesc,
                internalName -> openClassResource(loader, internalName));
    }

    public static boolean hasNonEmptyOverride(final String startInternalName,
                                              final String noopBaseInternalName,
                                              final String methodName,
                                              final String methodDesc,
                                              final BytecodeProvider provider) {
        String current = startInternalName;
        int depth = 0;
        while (current != null && depth++ < 64) {
            if (noopBaseInternalName.equals(current)) {
                return false;
            }
            if (OBJECT_INTERNAL.equals(current)) {
                return true;
            }

            final byte[] bytes;
            try {
                bytes = provider.readClassBytes(current);
            } catch (final IOException ex) {
                LOGGER.warn("[SSOptimizer] 读取插件字节码失败，按活跃推进保守处理: " + current, ex);
                return true;
            }
            if (bytes == null) {
                return true;
            }

            final MethodInspection inspection = inspectClass(bytes, methodName, methodDesc);
            if (inspection.declared) {
                return inspection.nonEmpty;
            }
            current = inspection.superInternalName;
        }
        return true;
    }

    private static MethodInspection inspectClass(final byte[] bytes,
                                                 final String methodName,
                                                 final String methodDesc) {
        final MethodInspection inspection = new MethodInspection();
        final ClassReader reader = new ClassReader(bytes);
        reader.accept(new ClassVisitor(Opcodes.ASM9) {

            @Override
            public void visit(final int version, final int access, final String name,
                              final @Nullable String signature, final @Nullable String superName,
                              final String @Nullable [] interfaces) {
                inspection.superInternalName = superName;
            }

            @Override
            public @Nullable MethodVisitor visitMethod(final int access, final String name, final String descriptor,
                                                       final @Nullable String signature,
                                                       final String @Nullable [] exceptions) {
                if (!methodName.equals(name) || !methodDesc.equals(descriptor)) {
                    return null;
                }
                inspection.declared = true;
                if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                    inspection.nonEmpty = true;
                    return null;
                }
                return new EmptyVoidMethodDetector(inspection);
            }

        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return inspection;
    }

    private static byte @Nullable [] openClassResource(final @Nullable ClassLoader loader, final String internalName)
            throws IOException {
        final String resource = internalName + ".class";
        final InputStream stream = loader != null
                ? loader.getResourceAsStream(resource)
                : ClassLoader.getSystemResourceAsStream(resource);
        if (stream == null) {
            return null;
        }
        try (InputStream in = stream) {
            return in.readAllBytes();
        }
    }

    private static String internalNameOf(final String className) {
        return className.replace('.', '/');
    }

    @FunctionalInterface
    public interface BytecodeProvider { byte @Nullable [] readClassBytes(String internalName) throws IOException; }

    private static final class MethodInspection {

        @Nullable
        String  superInternalName;
        boolean declared;
        boolean nonEmpty;

    }

    private static final class EmptyVoidMethodDetector extends MethodVisitor {

        private final MethodInspection inspection;

        private EmptyVoidMethodDetector(final MethodInspection inspection) {
            super(Opcodes.ASM9);
            this.inspection = inspection;
        }

        @Override
        public void visitInsn(final int opcode) {
            if (opcode != Opcodes.RETURN && opcode != Opcodes.NOP) {
                inspection.nonEmpty = true;
            }
        }

        @Override
        public void visitIntInsn(final int opcode, final int operand) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitVarInsn(final int opcode, final int varIndex) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitTypeInsn(final int opcode, final String type) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitFieldInsn(final int opcode, final String owner, final String name, final String descriptor) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitMethodInsn(final int opcode, final String owner, final String name,
                                    final String descriptor, final boolean isInterface) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitInvokeDynamicInsn(final String name, final String descriptor,
                                           final Handle bootstrapMethodHandle,
                                           final Object... bootstrapMethodArguments) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitJumpInsn(final int opcode, final Label label) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitLdcInsn(final Object value) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitIincInsn(final int varIndex, final int increment) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitTableSwitchInsn(final int min, final int max,
                                         final Label dflt,
                                         final Label... labels) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitLookupSwitchInsn(final Label dflt,
                                          final int[] keys,
                                          final Label[] labels) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitMultiANewArrayInsn(final String descriptor, final int numDimensions) {
            inspection.nonEmpty = true;
        }

    }

}
