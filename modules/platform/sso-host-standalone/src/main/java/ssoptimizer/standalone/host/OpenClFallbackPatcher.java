package ssoptimizer.standalone.host;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.util.ArrayList;

final class OpenClFallbackPatcher {

    static final String TARGET_INTERNAL_NAME          = "org/lwjgl/opencl/CL";
    static final String LWJGL_EXCEPTION_INTERNAL_NAME = "org/lwjgl/LWJGLException";
    static final String UNSUPPORTED_MESSAGE           = "OpenCL is not supported under LWJGL 3";

    private OpenClFallbackPatcher() {
    }

    static byte[] patch(byte[] bytecode) {
        ClassNode classNode = new ClassNode();
        new ClassReader(bytecode).accept(classNode, 0);
        boolean patched = false;
        for (MethodNode method : classNode.methods) {
            if ("isCreated".equals(method.name) && "()Z".equals(method.desc)) {
                rewriteIsCreated(method);
                patched = true;
            } else if ("create".equals(method.name) && "()V".equals(method.desc)) {
                rewriteCreate(method);
                patched = true;
            }
        }
        if (!patched) {
            return bytecode;
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        classNode.accept(writer);
        return writer.toByteArray();
    }

    private static void rewriteIsCreated(MethodNode method) {
        resetBody(method);
        InsnList insns = new InsnList();
        insns.add(new InsnNode(Opcodes.ICONST_0));
        insns.add(new InsnNode(Opcodes.IRETURN));
        method.instructions = insns;
        method.maxStack = 1;
        method.maxLocals = 0;
    }

    private static void rewriteCreate(MethodNode method) {
        resetBody(method);
        InsnList insns = new InsnList();
        insns.add(new TypeInsnNode(Opcodes.NEW, LWJGL_EXCEPTION_INTERNAL_NAME));
        insns.add(new InsnNode(Opcodes.DUP));
        insns.add(new LdcInsnNode(UNSUPPORTED_MESSAGE));
        insns.add(new MethodInsnNode(
                Opcodes.INVOKESPECIAL,
                LWJGL_EXCEPTION_INTERNAL_NAME,
                "<init>",
                "(Ljava/lang/String;)V",
                false
        ));
        insns.add(new InsnNode(Opcodes.ATHROW));
        method.instructions = insns;
        method.maxStack = 3;
        method.maxLocals = 0;
        if (method.exceptions == null) {
            method.exceptions = new ArrayList<>();
        }
        if (!method.exceptions.contains(LWJGL_EXCEPTION_INTERNAL_NAME)) {
            method.exceptions.add(LWJGL_EXCEPTION_INTERNAL_NAME);
        }
    }

    private static void resetBody(MethodNode method) {
        method.instructions.clear();
        if (method.tryCatchBlocks != null) {
            method.tryCatchBlocks.clear();
        }
        if (method.localVariables != null) {
            method.localVariables.clear();
        }
    }

}
