package github.kasuminova.ssfwlib.pipeline;

import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

public final class CallUtilsClassProcessor implements UnaryOperator<byte @Nullable []> {

    private static final String BRIDGE_OWNER = "github/kasuminova/ssfwlib/pipeline/FwCallBridge";

    private record MethodKey(String name, String desc) {
    }

    private static final Map<MethodKey, String> BRIDGE_METHODS = Map.ofEntries(
            Map.entry(new MethodKey("callMethod", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"),
                    "callMethod"),
            Map.entry(new MethodKey("callStaticMethod",
                    "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"), "callStaticMethod"),
            Map.entry(new MethodKey("callStaticMethod2",
                    "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"), "callStaticMethod2"),
            Map.entry(new MethodKey("setField", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;)V"), "setField"),
            Map.entry(new MethodKey("getField", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;"), "getField"),
            Map.entry(new MethodKey("setStaticField", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;)V"),
                    "setStaticField"),
            Map.entry(new MethodKey("getStaticField", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;"),
                    "getStaticField"),
            Map.entry(new MethodKey("setStaticField2", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;)V"),
                    "setStaticField2"),
            Map.entry(new MethodKey("getStaticField2", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;"),
                    "getStaticField2"),
            Map.entry(new MethodKey("isInstanceOf", "(Ljava/lang/Object;Ljava/lang/String;)Z"), "isInstanceOf"),
            Map.entry(new MethodKey("isInstanceOf", "(Ljava/lang/Class;Ljava/lang/String;)Z"), "isInstanceOfClass"),
            Map.entry(new MethodKey("newInstance", "(Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"), "newInstance"),
            Map.entry(new MethodKey("newInstance2", "(Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"), "newInstance2"),
            Map.entry(new MethodKey("hasMethod", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Z"), "hasMethod"),
            Map.entry(new MethodKey("hasStaticMethod", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Z"), "hasStaticMethod"),
            Map.entry(new MethodKey("hasStaticMethod2", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)Z"), "hasStaticMethod2"),
            Map.entry(new MethodKey("hasField", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Z"), "hasField"),
            Map.entry(new MethodKey("hasStaticField", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Z"), "hasStaticField"),
            Map.entry(new MethodKey("hasStaticField2", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)Z"), "hasStaticField2")
    );

    @Override
    public byte @Nullable [] apply(final byte @Nullable [] input) {
        if (input == null || input.length == 0) {
            return null;
        }
        final ClassReader reader = new ClassReader(input);
        final ClassNode node = new ClassNode();
        reader.accept(node, 0);

        int replacedCount = 0;
        final List<String> unknownNatives = new ArrayList<>();
        for (final MethodNode method : node.methods) {
            if ((method.access & Opcodes.ACC_NATIVE) == 0) {
                continue;
            }
            if ((method.access & Opcodes.ACC_STATIC) == 0) {
                unknownNatives.add(method.name + method.desc);
                continue;
            }
            final String bridgeName = BRIDGE_METHODS.get(new MethodKey(method.name, method.desc));
            if (bridgeName == null) {
                unknownNatives.add(method.name + method.desc);
                continue;
            }
            rewriteToBridge(method, bridgeName);
            replacedCount++;
        }

        if (replacedCount == 0 && unknownNatives.isEmpty()) {
            return null;
        }
        CallUtilsBridgeState.recordTransform(replacedCount, unknownNatives);
        if (replacedCount == 0) {
            return null;
        }
        final ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static void rewriteToBridge(final MethodNode method, final String bridgeName) {
        method.access &= ~Opcodes.ACC_NATIVE;
        final Type[] argTypes = Type.getArgumentTypes(method.desc);
        final Type returnType = Type.getReturnType(method.desc);

        final InsnList insns = new InsnList();
        int localSlot = 0;
        for (final Type argType : argTypes) {
            insns.add(new VarInsnNode(argType.getOpcode(Opcodes.ILOAD), localSlot));
            localSlot += argType.getSize();
        }
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE_OWNER, bridgeName, method.desc, false));
        insns.add(new InsnNode(returnType.getOpcode(Opcodes.IRETURN)));

        method.instructions = insns;
        method.tryCatchBlocks = List.of();
        method.localVariables = null;
        method.maxLocals = localSlot;
        method.maxStack = Math.max(localSlot, returnType.getSize());
    }

}
