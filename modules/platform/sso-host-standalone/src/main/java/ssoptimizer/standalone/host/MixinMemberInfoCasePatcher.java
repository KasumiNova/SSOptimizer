package ssoptimizer.standalone.host;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

final class MixinMemberInfoCasePatcher {

    static final String         TARGET_INTERNAL_NAME = "org/spongepowered/asm/mixin/injection/struct/MemberInfo";
    private static final String MATCHES_NAME         = "matches";
    private static final String MATCHES_DESC         = "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)"
            + "Lorg/spongepowered/asm/mixin/injection/selectors/MatchResult;";

    private MixinMemberInfoCasePatcher() {
    }

    // Starsector 混淆成员名存在仅大小写不同的同描述符字段与方法（如 oO0000 与 OO0000、ø00000 与 Ø00000），
    // Mixin 上游 MemberInfo.matches 使用 equalsIgnoreCase 会让 TargetSelector 在达到 maxMatchCount=1 时提前选中错误成员。
    static byte[] patch(byte[] bytecode) {
        ClassNode classNode = new ClassNode();
        new ClassReader(bytecode).accept(classNode, 0);

        MethodNode matchesMethod = null;
        for (MethodNode method : classNode.methods) {
            if (MATCHES_NAME.equals(method.name) && MATCHES_DESC.equals(method.desc)) {
                matchesMethod = method;
                break;
            }
        }
        if (matchesMethod == null) {
            throw new IllegalStateException("未找到 MemberInfo.matches(String, String, String) 目标方法");
        }

        int replaced = 0;
        for (AbstractInsnNode insn = matchesMethod.instructions.getFirst(); insn != null;) {
            AbstractInsnNode next = insn.getNext();
            if (insn instanceof MethodInsnNode call
                    && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                    && "java/lang/String".equals(call.owner)
                    && "equalsIgnoreCase".equals(call.name)
                    && "(Ljava/lang/String;)Z".equals(call.desc)) {
                matchesMethod.instructions.insertBefore(call, new InsnNode(Opcodes.POP2));
                matchesMethod.instructions.set(call, new InsnNode(Opcodes.ICONST_0));
                replaced++;
            }
            insn = next;
        }
        if (replaced != 1) {
            throw new IllegalStateException(
                    "MemberInfo.matches 中的 String.equalsIgnoreCase 调用数量异常: expected=1, actual=" + replaced);
        }

        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        classNode.accept(writer);
        return writer.toByteArray();
    }

}
