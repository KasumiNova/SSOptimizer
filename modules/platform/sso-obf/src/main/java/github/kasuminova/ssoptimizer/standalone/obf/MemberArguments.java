package github.kasuminova.ssoptimizer.standalone.obf;

import java.util.ArrayList;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

final class MemberArguments {
    private static final String TRANSLATE_DESC = "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/String;";
    private static final String WRAP_DESC = "(Ljava/lang/invoke/MethodHandle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;";

    private MemberArguments() {}

    private record Target(int trailing, String helper, boolean wrapVirtual) {}
    private record Site(MethodInsnNode call, Target target) {}

    static boolean rewrite(String owner, MethodNode method) {
        if (ObfReflectionNames.INTERNAL_NAME.equals(owner) || method.instructions.size() == 0) {
            return false;
        }
        var sites = new ArrayList<Site>();
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (!(insn instanceof MethodInsnNode call)) continue;
            Target target = target(call);
            if (target != null && !alreadyRewritten(call, target)) {
                sites.add(new Site(call, target));
            }
        }
        if (sites.isEmpty()) return false;

        int scratchBase = method.maxLocals;
        int maxScratchUsed = 0;
        int extraStack = 0;
        for (Site site : sites) {
            Target target = site.target();
            MethodInsnNode call = site.call();
            if (target.wrapVirtual()) {
                rewriteFindVirtual(method, call, scratchBase);
                maxScratchUsed = Math.max(maxScratchUsed, 3);
            } else {
                rewriteStandard(method, call, target, scratchBase);
                maxScratchUsed = Math.max(maxScratchUsed, target.trailing() + 1);
                if (target.trailing() == 0) {
                    extraStack = Math.max(extraStack, 1);
                }
            }
        }
        method.maxLocals = Math.max(method.maxLocals, scratchBase + maxScratchUsed);
        method.maxStack += extraStack;
        return true;
    }

    private static void rewriteStandard(MethodNode method, MethodInsnNode call, Target target, int scratchBase) {
        int trailing = target.trailing();
        InsnList before = new InsnList();
        for (int i = trailing - 1; i >= 0; i--) {
            before.add(new VarInsnNode(Opcodes.ASTORE, scratchBase + i));
        }
        int nameSlot = scratchBase + trailing;
        before.add(new VarInsnNode(Opcodes.ASTORE, nameSlot));
        before.add(new InsnNode(Opcodes.DUP));
        before.add(new VarInsnNode(Opcodes.ALOAD, nameSlot));
        before.add(new MethodInsnNode(Opcodes.INVOKESTATIC, ObfReflectionNames.INTERNAL_NAME, target.helper(), TRANSLATE_DESC, false));
        for (int i = 0; i < trailing; i++) {
            before.add(new VarInsnNode(Opcodes.ALOAD, scratchBase + i));
        }
        method.instructions.insertBefore(call, before);
    }

    private static void rewriteFindVirtual(MethodNode method, MethodInsnNode call, int scratchBase) {
        int typeSlot = scratchBase;
        int nameSlot = scratchBase + 1;
        int refcSlot = scratchBase + 2;
        InsnList before = new InsnList();
        before.add(new VarInsnNode(Opcodes.ASTORE, typeSlot));
        before.add(new VarInsnNode(Opcodes.ASTORE, nameSlot));
        before.add(new InsnNode(Opcodes.DUP));
        before.add(new VarInsnNode(Opcodes.ASTORE, refcSlot));
        before.add(new InsnNode(Opcodes.DUP));
        before.add(new VarInsnNode(Opcodes.ALOAD, nameSlot));
        before.add(new MethodInsnNode(Opcodes.INVOKESTATIC, ObfReflectionNames.INTERNAL_NAME, "methodName", TRANSLATE_DESC, false));
        before.add(new InsnNode(Opcodes.DUP));
        before.add(new VarInsnNode(Opcodes.ASTORE, nameSlot));
        before.add(new VarInsnNode(Opcodes.ALOAD, typeSlot));
        method.instructions.insertBefore(call, before);

        InsnList after = new InsnList();
        after.add(new VarInsnNode(Opcodes.ALOAD, refcSlot));
        after.add(new VarInsnNode(Opcodes.ALOAD, nameSlot));
        after.add(new VarInsnNode(Opcodes.ALOAD, typeSlot));
        after.add(new MethodInsnNode(Opcodes.INVOKESTATIC, ObfReflectionNames.INTERNAL_NAME, "wrapLookupHandle", WRAP_DESC, false));
        method.instructions.insert(call, after);
    }

    private static boolean alreadyRewritten(MethodInsnNode call, Target target) {
        if (target.wrapVirtual()) {
            AbstractInsnNode cursor = call.getNext();
            for (int i = 0; i < 3; i++) {
                if (cursor == null || cursor.getOpcode() != Opcodes.ALOAD) return false;
                cursor = cursor.getNext();
            }
            return cursor instanceof MethodInsnNode wrap
                    && wrap.getOpcode() == Opcodes.INVOKESTATIC
                    && ObfReflectionNames.INTERNAL_NAME.equals(wrap.owner)
                    && "wrapLookupHandle".equals(wrap.name)
                    && WRAP_DESC.equals(wrap.desc);
        }
        AbstractInsnNode cursor = call.getPrevious();
        for (int i = 0; i < target.trailing(); i++) {
            if (cursor == null || cursor.getOpcode() != Opcodes.ALOAD) return false;
            cursor = cursor.getPrevious();
        }
        return cursor instanceof MethodInsnNode translate
                && translate.getOpcode() == Opcodes.INVOKESTATIC
                && ObfReflectionNames.INTERNAL_NAME.equals(translate.owner)
                && target.helper().equals(translate.name)
                && TRANSLATE_DESC.equals(translate.desc);
    }

    private static Target target(MethodInsnNode call) {
        if (call.getOpcode() != Opcodes.INVOKEVIRTUAL) return null;
        return switch (call.owner) {
            case "java/lang/Class" -> switch (call.name + call.desc) {
                case "getField(Ljava/lang/String;)Ljava/lang/reflect/Field;" -> new Target(0, "publicFieldName", false);
                case "getDeclaredField(Ljava/lang/String;)Ljava/lang/reflect/Field;" -> new Target(0, "declaredFieldName", false);
                case "getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;" -> new Target(1, "publicMethodName", false);
                case "getDeclaredMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;" -> new Target(1, "declaredMethodName", false);
                default -> null;
            };
            case "java/lang/invoke/MethodHandles$Lookup" -> switch (call.name + call.desc) {
                case "findGetter(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;",
                        "findSetter(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;",
                        "findStaticGetter(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;",
                        "findStaticSetter(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;",
                        "findVarHandle(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;",
                        "findStaticVarHandle(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;" ->
                        new Target(1, "fieldName", false);
                case "findVirtual(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;" ->
                        new Target(1, "methodName", true);
                case "findStatic(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;" ->
                        new Target(1, "methodName", false);
                case "findSpecial(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;" ->
                        new Target(2, "methodName", false);
                default -> null;
            };
            case "com/thoughtworks/xstream/XStream" -> switch (call.name + call.desc) {
                case "aliasField(Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;)V",
                        "useAttributeFor(Ljava/lang/Class;Ljava/lang/String;)V",
                        "omitField(Ljava/lang/Class;Ljava/lang/String;)V",
                        "addImplicitCollection(Ljava/lang/Class;Ljava/lang/String;)V",
                        "addImplicitArray(Ljava/lang/Class;Ljava/lang/String;)V" ->
                        new Target(0, "fieldName", false);
                case "aliasAttribute(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V",
                        "addImplicitCollection(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)V",
                        "addImplicitArray(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V" ->
                        new Target(1, "fieldName", false);
                case "addImplicitCollection(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Class;)V",
                        "addImplicitArray(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Class;)V",
                        "addImplicitMap(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;)V" ->
                        new Target(2, "fieldName", false);
                case "addImplicitMap(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;)V" ->
                        new Target(3, "fieldName", false);
                default -> null;
            };
            default -> null;
        };
    }
}
