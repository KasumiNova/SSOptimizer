package github.kasuminova.ssoptimizer.common.campaign;

import org.apache.log4j.Logger;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.io.InputStream;

/**
 * 通过读取字节码判断插件类是否覆写了非空推进方法，全程不使用 Java 反射。
 * 无法读取字节码资源时（例如动态编译脚本）保守返回 {@code true}。
 */
public final class CampaignHookClassifier {
    private static final Logger LOGGER = Logger.getLogger(CampaignHookClassifier.class);
    public static final String BASE_HULL_MOD_INTERNAL = "com/fs/starfarer/api/combat/BaseHullMod";
    public static final String HULL_MOD_ADVANCE_NAME = "advanceInCampaign";
    public static final String HULL_MOD_ADVANCE_DESC = "(Lcom/fs/starfarer/api/fleet/FleetMemberAPI;F)V";

    public static final String BASE_MARKET_CONDITION_INTERNAL =
            "com/fs/starfarer/api/impl/campaign/econ/BaseMarketConditionPlugin";
    public static final String MARKET_CONDITION_ADVANCE_NAME = "advance";
    public static final String MARKET_CONDITION_ADVANCE_DESC = "(F)V";

    private static final String OBJECT_INTERNAL = "java/lang/Object";

    private static final ClassValue<Boolean> HULL_MOD_ACTIVE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return hasNonEmptyOverride(type, BASE_HULL_MOD_INTERNAL,
                    HULL_MOD_ADVANCE_NAME, HULL_MOD_ADVANCE_DESC);
        }
    };

    private static final ClassValue<Boolean> MARKET_CONDITION_ACTIVE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return hasNonEmptyOverride(type, BASE_MARKET_CONDITION_INTERNAL,
                    MARKET_CONDITION_ADVANCE_NAME, MARKET_CONDITION_ADVANCE_DESC);
        }
    };

    private CampaignHookClassifier() {
    }

    public static boolean hasShipCampaignAdvance(final Object effect) {
        return effect != null && HULL_MOD_ACTIVE.get(effect.getClass());
    }

    public static boolean hasMarketConditionAdvance(final Object plugin) {
        return plugin != null && MARKET_CONDITION_ACTIVE.get(plugin.getClass());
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
                              final String signature, final String superName, final String[] interfaces) {
                inspection.superInternalName = superName;
            }

            @Override
            public MethodVisitor visitMethod(final int access, final String name, final String descriptor,
                                             final String signature, final String[] exceptions) {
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

    private static byte[] openClassResource(final ClassLoader loader, final String internalName) throws IOException {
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
    public interface BytecodeProvider {
        byte[] readClassBytes(String internalName) throws IOException;
    }

    private static final class MethodInspection {
        String superInternalName;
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
                                           final org.objectweb.asm.Handle bootstrapMethodHandle,
                                           final Object... bootstrapMethodArguments) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitJumpInsn(final int opcode, final org.objectweb.asm.Label label) {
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
                                         final org.objectweb.asm.Label dflt,
                                         final org.objectweb.asm.Label... labels) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitLookupSwitchInsn(final org.objectweb.asm.Label dflt,
                                          final int[] keys,
                                          final org.objectweb.asm.Label[] labels) {
            inspection.nonEmpty = true;
        }

        @Override
        public void visitMultiANewArrayInsn(final String descriptor, final int numDimensions) {
            inspection.nonEmpty = true;
        }
    }
}
