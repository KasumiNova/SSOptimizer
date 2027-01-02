package github.kasuminova.ssoptimizer.asm.combat;

import github.kasuminova.ssoptimizer.bootstrap.AsmClassProcessor;
import github.kasuminova.ssoptimizer.bootstrap.AsmCommonSuperClassResolver;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 在原版核心 AI（{@code BasicShipAI}、{@code FighterAI}、{@code DroneAI}）的 {@code advance(float)}
 * 入口与全部退出路径原地织入 {@code try/finally}，成对调用 {@code ModAiParallelBridge.onVanillaAiEnter/Exit}。
 * Mixin 的 {@code @Inject(at = @At("RETURN"))} 无法覆盖异常退出路径，而模组包装器的 {@code catch} 块可能访问
 * 非线程安全状态，必须在正常返回与异常抛出两条路径上都恢复锁状态，因此使用 ASM 原地包裹方法体而不重命名原方法。
 */
public final class VanillaAiPassThroughProcessor implements AsmClassProcessor {

    public static final String TARGET_METHOD = "advance";
    public static final String TARGET_DESC   = "(F)V";

    private static final Logger LOGGER = Logger.getLogger(VanillaAiPassThroughProcessor.class);

    private static final String DEFAULT_BRIDGE_OWNER = "github/kasuminova/ssoptimizer/common/combat/ai/ModAiParallelBridge";

    private static final String ENTER_METHOD = "onVanillaAiEnter";
    private static final String ENTER_DESC   = "()I";
    private static final String EXIT_METHOD  = "onVanillaAiExit";
    private static final String EXIT_DESC    = "(I)V";

    private static final Set<String> DEFAULT_TARGETS = Set.of(
            GameClassNames.BASIC_SHIP_AI,
            GameClassNames.FIGHTER_AI,
            GameClassNames.DRONE_AI
    );

    private final Set<String> targetClasses;
    private final String      bridgeOwner;

    public VanillaAiPassThroughProcessor() {
        this(DEFAULT_TARGETS, DEFAULT_BRIDGE_OWNER);
    }

    VanillaAiPassThroughProcessor(final Set<String> targetClasses, final String bridgeOwner) {
        this.targetClasses = targetClasses;
        this.bridgeOwner = bridgeOwner;
    }

    @Override
    public byte @Nullable [] process(final byte[] classfileBuffer) {
        final ClassReader reader = new ClassReader(classfileBuffer);
        final String className = reader.getClassName();
        if (!targetClasses.contains(className)) {
            return null;
        }

        final ClassNode classNode = new ClassNode(Opcodes.ASM9);
        reader.accept(classNode, ClassReader.SKIP_FRAMES);

        boolean transformed = false;
        for (final MethodNode method : classNode.methods) {
            if (TARGET_METHOD.equals(method.name)
                    && TARGET_DESC.equals(method.desc)
                    && (method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE | Opcodes.ACC_STATIC)) == 0
                    && method.instructions.size() > 0) {
                wrapWithTryFinally(method, bridgeOwner);
                transformed = true;
                break;
            }
        }

        if (!transformed) {
            LOGGER.error("[SSOptimizer] VanillaAiPassThroughProcessor 未找到目标方法 "
                    + className + "." + TARGET_METHOD + TARGET_DESC + "，保持原版字节码");
            return null;
        }

        final ClassWriter writer = AsmCommonSuperClassResolver.newClassWriter(ClassWriter.COMPUTE_FRAMES);
        classNode.accept(writer);
        return writer.toByteArray();
    }

    private static void wrapWithTryFinally(final MethodNode method, final String bridgeOwner) {
        final int tokenLocal = method.maxLocals;
        final int exLocal = method.maxLocals + 1;

        final List<AbstractInsnNode> returns = new ArrayList<>();
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() == Opcodes.RETURN) {
                returns.add(insn);
            }
        }

        final LabelNode tryStart = new LabelNode();
        final LabelNode tryEnd = new LabelNode();
        final LabelNode normalReturn = new LabelNode();
        final LabelNode catchHandler = new LabelNode();

        final InsnList prologue = new InsnList();
        prologue.add(new MethodInsnNode(Opcodes.INVOKESTATIC, bridgeOwner, ENTER_METHOD, ENTER_DESC, false));
        prologue.add(new VarInsnNode(Opcodes.ISTORE, tokenLocal));
        prologue.add(tryStart);
        method.instructions.insert(prologue);

        for (final AbstractInsnNode ret : returns) {
            method.instructions.set(ret, new JumpInsnNode(Opcodes.GOTO, normalReturn));
        }

        final InsnList epilogue = new InsnList();
        epilogue.add(tryEnd);
        if (!returns.isEmpty()) {
            epilogue.add(normalReturn);
            epilogue.add(new VarInsnNode(Opcodes.ILOAD, tokenLocal));
            epilogue.add(new MethodInsnNode(Opcodes.INVOKESTATIC, bridgeOwner, EXIT_METHOD, EXIT_DESC, false));
            epilogue.add(new InsnNode(Opcodes.RETURN));
        }
        epilogue.add(catchHandler);
        epilogue.add(new VarInsnNode(Opcodes.ASTORE, exLocal));
        epilogue.add(new VarInsnNode(Opcodes.ILOAD, tokenLocal));
        epilogue.add(new MethodInsnNode(Opcodes.INVOKESTATIC, bridgeOwner, EXIT_METHOD, EXIT_DESC, false));
        epilogue.add(new VarInsnNode(Opcodes.ALOAD, exLocal));
        epilogue.add(new InsnNode(Opcodes.ATHROW));
        method.instructions.add(epilogue);

        if (method.tryCatchBlocks == null) {
            method.tryCatchBlocks = new ArrayList<>(1);
        }
        // 放在原方法异常表末尾，确保不拦截原方法内部已有的 catch 块，仅在异常逃逸出方法体时恢复锁。
        method.tryCatchBlocks.add(new TryCatchBlockNode(tryStart, tryEnd, catchHandler, null));
        method.maxLocals = exLocal + 1;
    }

}
